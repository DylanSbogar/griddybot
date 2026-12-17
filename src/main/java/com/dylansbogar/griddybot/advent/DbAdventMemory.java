package com.dylansbogar.griddybot.advent;

import com.dylansbogar.griddybot.entities.AdventCheckedWindow;
import com.dylansbogar.griddybot.entities.AdventPost;
import com.dylansbogar.griddybot.repositories.AdventCheckedWindowRepository;
import com.dylansbogar.griddybot.repositories.AdventPostRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * The Advent Calendar's memory, kept in Postgres. postDate is the Melbourne date a recorded post is for, and slot which
 * post of that day it is.
 */
public class DbAdventMemory implements AdventMemory {
    private final AdventPostRepository postRepo;
    private final AdventCheckedWindowRepository checkedRepo;
    private final LocalDate postDate;
    private final int slot;

    public DbAdventMemory(AdventPostRepository postRepo, AdventCheckedWindowRepository checkedRepo,
                          LocalDate postDate, int slot) {
        this.postRepo = postRepo;
        this.checkedRepo = checkedRepo;
        this.postDate = postDate;
        this.slot = slot;
    }

    @Override
    public List<PostedMoment> posted() {
        return postRepo.findAll().stream()
                .filter(p -> p.getChannelId() != null) // the Christmas message quotes nothing
                .map(p -> new PostedMoment(p.getChannelId(), p.getSpanStart(), p.getSpanEnd(), p.getLink()))
                .toList();
    }

    @Override
    public List<CheckedSpan> checked() {
        return checkedRepo.findAll().stream()
                // Rows without a createdAt are legacy rows from the first run, which saved windows whose AI call had
                // failed. They were never really evaluated, so they must not block those windows.
                .filter(c -> c.getCreatedAt() != null)
                .map(c -> new CheckedSpan(c.getChannelId(), c.getSpanStart(), c.getSpanEnd()))
                .toList();
    }

    @Override
    public void recordChecked(String channelId, long first, long last) {
        checkedRepo.save(AdventCheckedWindow.builder().channelId(channelId).spanStart(first).spanEnd(last)
                .createdAt(Instant.now()).build());
    }

    @Override
    public void recordPosted(PostedMoment moment) {
        postRepo.save(AdventPost.builder()
                .postDate(postDate)
                .slot(slot)
                .channelId(moment.channelId())
                .spanStart(moment.start())
                .spanEnd(moment.end())
                .link(moment.link())
                .postedAt(Instant.now())
                .build());
    }
}
