package com.share.connect.ble;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class E01HotspotLog {
    private static final long STARTUP_WINDOW_MS = 30_000;
    private static final long MAX_LOG_BYTES = 4 * 1024 * 1024;
    private static final Pattern LOG_FILE = Pattern.compile("\\d+_KC2Log_.*\\d{14}\\.txt");
    private static final Pattern RECORD = Pattern.compile(
            "^(\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\d+)\\s+\\d+\\s+\\w\\s+hostapd\\s*:\\s*(.*)$");
    private static final Pattern CHANNEL = Pattern.compile(
            "Mode: IEEE 802\\.11[a-z]+\\s+Channel: (\\d{1,3})\\s+Frequency: (\\d{4}) MHz");

    private E01HotspotLog() {}

    static int read(File directory, File proc, long bootTimeMs, long ticksPerSecond) {
        if (ticksPerSecond <= 0 || !directory.isDirectory()) return 0;
        File[] processes = proc.listFiles((dir, name) -> Character.isDigit(name.charAt(0)));
        if (processes == null) return 0;
        for (File process : processes) {
            long start = hostapdStartTicks(process);
            if (start < 0) continue;
            int frequency = readStartup(directory, process.getName(), bootTimeMs + start * 1000 / ticksPerSecond);
            if (frequency != 0 && hostapdStartTicks(process) == start) return frequency;
        }
        return 0;
    }

    private static long hostapdStartTicks(File process) {
        String prefix = process.getName() + " (hostapd) ";
        try (BufferedReader reader = new BufferedReader(new FileReader(new File(process, "stat")))) {
            String stat = reader.readLine();
            if (stat == null || !stat.startsWith(prefix)) return -1;
            String[] fields = stat.substring(prefix.length()).split(" +");
            // starttime is field 22. The state at fields[0] is field 3 in /proc/PID/stat.
            return fields.length > 19 && !fields[0].equals("Z") ? Long.parseLong(fields[19]) : -1;
        } catch (IOException | NumberFormatException unavailable) {
            return -1;
        }
    }

    private static int readStartup(File directory, String pid, long startedAtMs) {
        long earliestMs = startedAtMs - 1_000;
        Date deadline = new Date(startedAtMs + STARTUP_WINDOW_MS);
        SimpleDateFormat fileClock = new SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT);
        String firstFileStamp = fileClock.format(new Date(earliestMs));
        String lastFileStamp = fileClock.format(deadline);
        File[] logs = directory.listFiles((dir, name) -> LOG_FILE.matcher(name).matches());
        if (logs == null) return 0;
        Arrays.sort(logs);
        int first = logs.length;
        // KC2Log names include the rotation sequence and when each capture started.
        while (first > 0) {
            first--;
            if (fileStamp(logs[first]).compareTo(firstFileStamp) < 0) break;
        }

        SimpleDateFormat clock = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT);
        String earliest = clock.format(new Date(earliestMs));
        String latest = clock.format(deadline);
        boolean crossesYear = earliest.compareTo(latest) > 0;
        int selected = 0;
        int enabled = 0;
        // shortcut: E01 restarts hostapd for channel changes. Use channel-switch events if a firmware changes it in place.
        for (int i = first; i < logs.length; i++) {
            File log = logs[i];
            if (fileStamp(log).compareTo(lastFileStamp) > 0) break;
            if (log.lastModified() < earliestMs || log.length() > MAX_LOG_BYTES) continue;
            try (BufferedReader reader = new BufferedReader(new FileReader(log))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.contains(" hostapd ")) continue;
                    Matcher event = RECORD.matcher(line);
                    if (!event.matches() || !event.group(2).equals(pid)) continue;
                    String stamp = event.group(1);
                    boolean afterStart = stamp.compareTo(earliest) >= 0;
                    boolean beforeDeadline = stamp.compareTo(latest) <= 0;
                    if (!(crossesYear ? afterStart || beforeDeadline : afterStart && beforeDeadline)) continue;

                    String message = event.group(3).trim();
                    Matcher channel = CHANNEL.matcher(message);
                    if (channel.matches()) {
                        int mhz = E01WifiCompat.driverFrequencyMhz(Integer.parseInt(channel.group(1)), 0);
                        selected = mhz == Integer.parseInt(channel.group(2)) ? mhz : 0;
                    } else if (message.equals("ap0: AP-ENABLED")) {
                        enabled = selected;
                    } else if (message.equals("ap0: AP-DISABLED")) {
                        enabled = selected = 0;
                    }
                }
            } catch (IOException unavailable) {
                // The current KC2Log file may have rotated since listing it.
            }
        }
        return enabled;
    }

    private static String fileStamp(File log) {
        String name = log.getName();
        int extension = name.length() - ".txt".length();
        return name.substring(extension - 14, extension);
    }
}
