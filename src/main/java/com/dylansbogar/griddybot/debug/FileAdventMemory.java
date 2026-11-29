package com.dylansbogar.griddybot.debug;

import com.dylansbogar.griddybot.advent.AdventMemory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * The debug tool's memory: two local TSV files in .timecapsule/ (gitignored). It always reads them, but only writes
 * when record is true (the --record flag), so tuning runs don't block moments. The live bot uses Postgres instead.
 */
public class FileAdventMemory implements AdventMemory {
    private static final Path USED_FILE = Path.of(".timecapsule", "used-moments.tsv");
    private static final Path CHECKED_FILE = Path.of(".timecapsule", "checked-windows.tsv");

    private final boolean record;

    public FileAdventMemory(boolean record) {
        this.record = record;
    }

    @Override
    public List<PostedMoment> posted() {
        List<PostedMoment> out = new ArrayList<>();
        try {
            if (Files.exists(USED_FILE)) {
                for (String line : Files.readAllLines(USED_FILE)) {
                    String[] p = line.split("\t");
                    if (p.length >= 4) out.add(new PostedMoment(p[0], Long.parseLong(p[1]), Long.parseLong(p[2]), p[3]));
                }
            }
        } catch (Exception e) {
            System.out.println("(could not read " + USED_FILE + ": " + e.getMessage() + ")");
        }
        return out;
    }

    @Override
    public List<CheckedSpan> checked() {
        List<CheckedSpan> out = new ArrayList<>();
        try {
            if (Files.exists(CHECKED_FILE)) {
                for (String line : Files.readAllLines(CHECKED_FILE)) {
                    String[] p = line.split("\t");
                    if (p.length >= 3) out.add(new CheckedSpan(p[0], Long.parseLong(p[1]), Long.parseLong(p[2])));
                }
            }
        } catch (Exception e) {
            System.out.println("(could not read " + CHECKED_FILE + ": " + e.getMessage() + ")");
        }
        return out;
    }

    @Override
    public void recordChecked(String channelId, long first, long last) {
        if (!record) return;
        append(CHECKED_FILE, channelId + "\t" + first + "\t" + last + "\n");
    }

    @Override
    public void recordPosted(PostedMoment m) {
        if (!record) return;
        append(USED_FILE, m.channelId() + "\t" + m.start() + "\t" + m.end() + "\t" + m.link() + "\t"
                + OffsetDateTime.now(ZoneOffset.UTC) + "\n");
        System.out.println("Recorded in " + USED_FILE + " so it won't be picked again.");
    }

    private static void append(Path file, String line) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {
            System.out.println("Could not write " + file + ": " + e.getMessage());
        }
    }
}
