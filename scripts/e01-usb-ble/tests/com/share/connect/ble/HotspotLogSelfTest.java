package com.share.connect.ble;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.text.SimpleDateFormat;
import java.util.Locale;

public final class HotspotLogSelfTest {
    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("e01-hotspot-log-test").toFile();
        File logs = new File(root, "KC2Log");
        File proc = new File(root, "proc");
        File process = new File(proc, "27820");
        File stat = new File(process, "stat");
        File first = new File(logs, "0147044_KC2Log_第3193次打火20261128175148.txt");
        File second = new File(logs, "0147045_KC2Log_第3193次打火20261128175202.txt");
        try {
            if (!logs.mkdirs() || !process.mkdirs()) throw new AssertionError("Cannot create fixtures");
            long start = new SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT).parse("20261128175200").getTime();
            long boot = start - 10_000;
            stat(stat, 1000);

            String twoGhz = "11-28 17:52:01.247 27820 27820 D hostapd : " +
                    "Mode: IEEE 802.11g  Channel: 11  Frequency: 2462 MHz\n";
            String fiveGhz = "11-28 17:52:01.247 27820 27820 D hostapd : " +
                    "Mode: IEEE 802.11a  Channel: 149  Frequency: 5745 MHz\n";
            String enabled = "11-28 17:52:02.256 27820 27820 I hostapd : ap0: AP-ENABLED \n";
            write(first, twoGhz);
            write(second, enabled.replace("27820", "27821") + enabled.replace("ap0", "wlan0"));
            expect(0, logs, proc, boot);
            write(second, enabled + enabled);
            expect(2462, logs, proc, boot);

            write(first, fiveGhz);
            expect(5745, logs, proc, boot);
            write(first, fiveGhz.replace("5745", "2462"));
            expect(0, logs, proc, boot);
            write(first, fiveGhz);
            write(second, enabled + enabled.replace("02.256", "04.001").replace("ENABLED", "DISABLED"));
            expect(0, logs, proc, boot);
            write(second, enabled);
            stat(stat, 2000);
            expect(0, logs, proc, boot);
            System.out.println("PASS E01 hostapd log replay for 2.4 GHz, 5 GHz and unavailable readings");
        } finally {
            for (File file : new File[] {first, second, logs, stat, process, proc, root}) {
                Files.deleteIfExists(file.toPath());
            }
        }
    }

    private static void write(File file, String text) throws Exception {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void stat(File file, int ticks) throws Exception {
        write(file, "27820 (hostapd) S 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 " + ticks + " 0\n");
    }

    private static void expect(int expected, File logs, File proc, long boot) throws Exception {
        for (File log : logs.listFiles()) {
            Files.setLastModifiedTime(log.toPath(), FileTime.fromMillis(boot + 30_000));
        }
        int actual = E01HotspotLog.read(logs, proc, boot, 100);
        if (actual != expected) throw new AssertionError("Expected " + expected + " MHz, got " + actual);
    }
}
