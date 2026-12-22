/*
 * Copyright (c) 2026 Jannis Munz
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.cantonsmart.internal;

import static org.openhab.binding.cantonsmart.internal.Checks.*;
import static org.openhab.binding.cantonsmart.internal.protocol.CantonFrame.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.openhab.binding.cantonsmart.internal.SerialCommandQueue.Coalesce;
import org.openhab.binding.cantonsmart.internal.protocol.CantonFrame;
import org.openhab.binding.cantonsmart.internal.protocol.LuciClient;
import org.openhab.binding.cantonsmart.internal.protocol.TunnelAccess;
import org.openhab.binding.cantonsmart.internal.protocol.TunnelClient;

/**
 * Tests of the command queue, the tunnel client, LUCI and the tunnel sharing logic against the fake device.
 *
 * @author Jannis Munz - Initial contribution
 */
public class QueueAndTunnelTest {

    public static void run() throws Exception {
        queue();
        tunnelClient();
        tunnelSharing();
        heldTunnelSurvivesNoAnswer();
        queueSurvivesError();
        tunnelStartFallback();
        luci();
    }

    static void queue() throws Exception {
        group("serial command queue");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        AtomicLong clock = new AtomicLong();
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        SerialCommandQueue q = new SerialCommandQueue(pool, 4, clock::get, warnings::add);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        Runnable blocker = () -> {
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        q.submit("block", null, Coalesce.NONE, 0, blocker);
        sleep(50);
        java.util.function.Function<String, Runnable> job = n -> () -> {
            int c = concurrent.incrementAndGet();
            maxConcurrent.accumulateAndGet(c, Math::max);
            order.add(n);
            sleep(5);
            concurrent.decrementAndGet();
        };
        q.submit("power ON", "power", Coalesce.LATEST_WINS, 0, job.apply("ON"));
        q.submit("input", "input", Coalesce.TAIL, 0, job.apply("input"));
        q.submit("vol 10", "volume", Coalesce.TAIL, 0, job.apply("vol10"));
        q.submit("vol 20", "volume", Coalesce.TAIL, 0, job.apply("vol20"));
        q.submit("power OFF", "power", Coalesce.LATEST_WINS, 0, job.apply("OFF"));
        check(q.size() == 3, "waiting ON removed by OFF, slider values merged (size " + q.size() + ")");
        q.submit("poll", "poll", Coalesce.DEDUPLICATE, 0, job.apply("poll"));
        check(!q.submit("poll", "poll", Coalesce.DEDUPLICATE, 0, job.apply("poll2")), "duplicate poll dropped");
        check(!q.submit("x", null, Coalesce.NONE, 0, job.apply("x")), "bounded queue rejects");
        gate.countDown();
        eventually(q::isIdle, 2000, "queue drained");
        check(order.equals(List.of("input", "vol20", "OFF", "poll")), "FIFO order kept: " + order);
        check(maxConcurrent.get() == 1, "never two jobs at once");

        order.clear();
        CountDownLatch gate2 = new CountDownLatch(1);
        q.submit("block", null, Coalesce.NONE, 0, () -> {
            try {
                gate2.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        sleep(50); // let the blocking job start
        q.submit("old", null, Coalesce.NONE, 1000, job.apply("old"));
        q.submit("vol 30", "volume", Coalesce.TAIL, 0, job.apply("vol30"));
        q.submit("input 2", "input", Coalesce.TAIL, 0, job.apply("input2"));
        q.submit("vol 40", "volume", Coalesce.TAIL, 0, job.apply("vol40"));
        clock.addAndGet(5000);
        gate2.countDown();
        eventually(q::isIdle, 2000, "queue drained again");
        check(order.equals(List.of("vol30", "input2", "vol40")) && warnings.size() >= 1,
                "expired job dropped, volume not merged across input: " + order + " " + warnings);

        order.clear();
        CountDownLatch gate3 = new CountDownLatch(1);
        q.submit("power ON", "power", Coalesce.LATEST_WINS, 0, () -> {
            try {
                gate3.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        sleep(50);
        q.submit("input", "input", Coalesce.TAIL, 0, true, job.apply("input"));
        q.submit("volume", "volume", Coalesce.TAIL, 0, true, job.apply("volume"));
        q.submit("power OFF", "power", Coalesce.LATEST_WINS, 0, job.apply("OFF"));
        List<String> dropped = q.discardDependent(); // power ON failed
        gate3.countDown();
        eventually(q::isIdle, 2000, "queue drained after discard");
        check(dropped.equals(List.of("input", "volume")) && order.equals(List.of("OFF")),
                "failed power ON discards waiting input/volume, a later OFF still runs: " + dropped + " " + order);
        q.close();
        check(!q.submit("late", null, Coalesce.NONE, 0, job.apply("late")), "closed queue rejects");
        pool.shutdown();
    }

    static void tunnelClient() throws Exception {
        group("tunnel client");
        try (FakeCantonDevice dev = FakeCantonDevice.soundbar().start()) {
            List<CantonFrame> pushes = Collections.synchronizedList(new ArrayList<>());
            AtomicInteger closed = new AtomicInteger();
            TunnelClient c = new TunnelClient("127.0.0.1", dev.tunnelPort(), 2000, pushes::add, closed::incrementAndGet,
                    m -> {
                    });
            c.connect();
            CantonFrame src = c.request(CantonFrame.of(CMD_SOURCE, TYPE_GET), f -> f.length() >= 3, 1000);
            check(src != null && src.u8(0) == 6, "request answered");
            c.send(CantonFrame.of(CMD_MUTE, TYPE_SET, 1));
            eventually(() -> pushes.stream().anyMatch(f -> f.isCommand(CMD_MUTE)), 1000, "push delivered");
            CantonFrame none = c.request(CantonFrame.of(CMD_VOLUME, TYPE_SET, 10), 300);
            check(none == null && c.isOpen(), "unanswered SET: null, connection stays open");
            dev.otherControllerConnects();
            eventually(() -> closed.get() == 1 && !c.isOpen(), 2000, "takeover detected as unexpected close");
            boolean failed = false;
            try {
                c.request(CantonFrame.of(CMD_SOURCE, TYPE_GET), 500);
            } catch (IOException e) {
                failed = true;
            }
            check(failed, "request on closed connection throws");
            c.close();
            TunnelClient refused = new TunnelClient("127.0.0.1", 1, 500, f -> {
            }, () -> {
            }, m -> {
            });
            boolean err = false;
            try {
                refused.connect();
            } catch (IOException e) {
                err = true;
            }
            check(err && !refused.isOpen(), "failed connect closes everything");
        }
    }

    static void tunnelSharing() throws Exception {
        group("tunnel sharing (exclusive / shared)");
        try (FakeCantonDevice dev = FakeCantonDevice.soundbar().start()) {
            AtomicLong clock = new AtomicLong(1_000_000);
            List<String> log = Collections.synchronizedList(new ArrayList<>());
            TunnelAccess access = new TunnelAccess(
                    (push, onClose) -> new TunnelClient("127.0.0.1", dev.tunnelPort(), 2000, push, onClose, m -> {
                    }), TunnelAccess.Policy.AUTO, f -> {
                    }, () -> false, log::add, clock::get);
            access.run(t -> t.request(CantonFrame.of(CMD_STANDBY, TYPE_GET), 1000));
            access.run(t -> t.request(CantonFrame.of(CMD_STANDBY, TYPE_GET), 1000));
            check(access.mode() == TunnelAccess.Mode.EXCLUSIVE && dev.tunnelConnections == 1,
                    "exclusive: one connection for several operations");
            dev.otherControllerConnects();
            eventually(() -> access.mode() == TunnelAccess.Mode.SHARED, 2000, "takeover switches to shared mode");
            int before = dev.tunnelConnections;
            CantonFrame f = access.run(t -> t.request(CantonFrame.of(CMD_SOURCE, TYPE_GET), 1000));
            check(f != null && dev.tunnelConnections == before + 1, "shared: short session per operation");
            sleep(100);
            check(access.mode() == TunnelAccess.Mode.SHARED, "short session does not hold the tunnel");
            clock.addAndGet(299_000);
            access.run(t -> null);
            check(access.mode() == TunnelAccess.Mode.SHARED, "no exclusive attempt before 5 min");
            clock.addAndGet(2_000);
            access.run(t -> null);
            check(access.mode() == TunnelAccess.Mode.EXCLUSIVE, "exclusive again after back-off");
            dev.otherControllerConnects();
            eventually(() -> access.mode() == TunnelAccess.Mode.SHARED, 2000, "second takeover");
            clock.addAndGet(301_000);
            access.run(t -> null);
            check(access.mode() == TunnelAccess.Mode.SHARED, "back-off grows to 10 min after a short exclusive phase");
            access.close();
        }
        try (FakeCantonDevice dev = FakeCantonDevice.soundbar().start()) {
            TunnelAccess shared = new TunnelAccess(
                    (push, onClose) -> new TunnelClient("127.0.0.1", dev.tunnelPort(), 2000, push, onClose, m -> {
                    }), TunnelAccess.Policy.SHARED, f -> {
                    }, () -> false, m -> {
                    }, System::currentTimeMillis);
            shared.run(t -> null);
            shared.run(t -> null);
            check(shared.mode() == TunnelAccess.Mode.SHARED && dev.tunnelConnections == 2,
                    "policy SHARED never holds the tunnel");
            dev.goAway();
            boolean failed = false;
            try {
                shared.run(t -> null);
            } catch (IOException e) {
                failed = true;
            }
            check(failed, "unreachable device raises IOException");
            shared.close();
        }
    }

    static void queueSurvivesError() throws Exception {
        group("serial command queue after an Error");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        SerialCommandQueue q = new SerialCommandQueue(pool, 4, System::currentTimeMillis, m -> {
        });
        q.submit("boom", null, Coalesce.NONE, 0, () -> {
            throw new NoClassDefFoundError("simulated after a bundle update");
        });
        sleep(200);
        CountDownLatch ran = new CountDownLatch(1);
        q.submit("after", null, Coalesce.NONE, 0, ran::countDown);
        check(ran.await(2, java.util.concurrent.TimeUnit.SECONDS), "a job after an Error still runs");
        pool.shutdownNow();
    }

    static void heldTunnelSurvivesNoAnswer() throws Exception {
        group("held tunnel and a missing answer");
        try (FakeCantonDevice dev = FakeCantonDevice.soundbar().start()) {
            AtomicLong clock = new AtomicLong(1_000_000);
            TunnelAccess access = new TunnelAccess(
                    (push, onClose) -> new TunnelClient("127.0.0.1", dev.tunnelPort(), 2000, push, onClose, m -> {
                    }), TunnelAccess.Policy.AUTO, f -> {
                    }, () -> false, m -> {
                    }, clock::get);
            access.run(t -> t.request(CantonFrame.of(CMD_STANDBY, TYPE_GET), 1000));
            boolean thrown = false;
            try {
                access.run(t -> {
                    throw new IOException("no valid answer"); // like the handler's NoAnswerException
                });
            } catch (IOException e) {
                thrown = true;
            }
            check(thrown && access.mode() == TunnelAccess.Mode.EXCLUSIVE, "one missing answer keeps exclusive mode");
            access.run(t -> t.request(CantonFrame.of(CMD_STANDBY, TYPE_GET), 1000));
            check(dev.tunnelConnections == 1, "the open connection is used further");
            access.close();
        }
    }

    static void tunnelStartFallback() throws Exception {
        group("tunnel start fallback via LUCI");
        try (FakeCantonDevice dev = FakeCantonDevice.soundbar()) {
            dev.tunnelNeedsStart = true;
            dev.start();
            LuciClient luci = new LuciClient("127.0.0.1", dev.luciPort(), 1000, m -> {
            }, () -> {
            }, m -> {
            });
            luci.connect();
            TunnelAccess access = new TunnelAccess(
                    (push, onClose) -> new TunnelClient("127.0.0.1", dev.tunnelPort(), 1000, push, onClose, m -> {
                    }), TunnelAccess.Policy.AUTO, f -> {
                    }, () -> {
                        try {
                            luci.send(LuciClient.TYPE_SET, LuciClient.MID_TUNNELING_START, "50006");
                            return true;
                        } catch (IOException e) {
                            return false;
                        }
                    }, m -> {
                    }, System::currentTimeMillis);
            try {
                access.run(t -> t.request(CantonFrame.of(CMD_STANDBY, TYPE_GET), 1000));
                check(false, "poll without tunnel start must fail");
            } catch (IOException expected) {
                check(dev.tunnelStarts == 0, "polling never requests a tunnel start (MID 111)");
            }
            access.close();
            access = new TunnelAccess(
                    (push, onClose) -> new TunnelClient("127.0.0.1", dev.tunnelPort(), 1000, push, onClose, m -> {
                    }), TunnelAccess.Policy.AUTO, f -> {
                    }, () -> {
                        try {
                            luci.send(LuciClient.TYPE_SET, LuciClient.MID_TUNNELING_START, "50006");
                            return true;
                        } catch (IOException e) {
                            return false;
                        }
                    }, m -> {
                    }, System::currentTimeMillis);
            CantonFrame f = access.run(t -> t.request(CantonFrame.of(CMD_STANDBY, TYPE_GET), 1000), true);
            check(f != null && dev.tunnelStarts == 1, "user command: tunnel start only after a failed connect");
            access.close();
            access = new TunnelAccess(
                    (push, onClose) -> new TunnelClient("127.0.0.1", dev.tunnelPort(), 1000, push, onClose, m -> {
                    }), TunnelAccess.Policy.AUTO, x -> {
                    }, () -> true, m -> {
                    }, System::currentTimeMillis);
            access.run(t -> null, true);
            check(dev.tunnelStarts == 1, "no tunnel start when the port is open");
            access.close();
            luci.close();
        }
    }

    static void luci() throws Exception {
        group("LUCI client");
        try (FakeCantonDevice dev = FakeCantonDevice.soundbar().start()) {
            List<LuciClient.Message> pushes = Collections.synchronizedList(new ArrayList<>());
            LuciClient c = new LuciClient("127.0.0.1", dev.luciPort(), 1000, pushes::add, () -> {
            }, m -> {
            });
            c.connect();
            check(dev.luciRegistrations == 1, "registered");
            LuciClient.Message m = c.request(LuciClient.TYPE_GET, LuciClient.MID_VOLUME, "");
            check(m != null && m.payload().equals("30"), "volume read");
            c.request(LuciClient.TYPE_SET, LuciClient.MID_VOLUME, "45");
            check(dev.netVolume == 45, "volume set");
            c.close();
            check(!c.isOpen(), "closed");
        }
        TimeUnit.MILLISECONDS.sleep(10);
    }
}
