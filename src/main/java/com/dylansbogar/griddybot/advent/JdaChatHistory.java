package com.dylansbogar.griddybot.advent;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.utils.TimeUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/** Reads chat history from Discord through JDA. */
public class JdaChatHistory implements ChatHistory {
    private final JDA jda;

    public JdaChatHistory(JDA jda) {
        this.jda = jda;
    }

    @Override
    public Optional<Channel> channel(String channelId) {
        MessageChannel channel = jda.getChannelById(MessageChannel.class, channelId);
        return channel == null ? Optional.empty()
                : Optional.of(new Channel(channel.getId(), channel.getName(), channel.getTimeCreated()));
    }

    @Override
    public List<ChatMessage> around(String channelId, long epochMillis) {
        MessageChannel channel = jda.getChannelById(MessageChannel.class, channelId);
        if (channel == null) return List.of();

        List<Message> raw = new ArrayList<>(channel
                .getHistoryAround(Long.toUnsignedString(TimeUtil.getDiscordTimestamp(epochMillis)), 100)
                .complete().getRetrievedHistory());
        Collections.reverse(raw); // JDA returns newest first; we want oldest first

        List<ChatMessage> out = new ArrayList<>();
        for (Message m : raw) {
            out.add(new ChatMessage(
                    m.getId(),
                    m.getChannel().getId(),
                    m.getAuthor().getId(),
                    m.getAuthor().getEffectiveName(),
                    m.getAuthor().isBot(),
                    m.getType().isSystem(),
                    m.getContentDisplay(),
                    m.getAttachments().stream().map(Message.Attachment::getFileName).toList(),
                    m.getTimeCreated(),
                    m.getReferencedMessage() == null ? null : m.getReferencedMessage().getId(),
                    m.getJumpUrl()));
        }
        return out;
    }
}
