package io.github.nico579.watch2notif;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static io.github.nico579.watch2notif.Models.*;
import static io.github.nico579.watch2notif.ProviderSupport.*;

/** New posts in one thread of a vBulletin 3 or 4 forum, twin of providers/vbulletin_thread.py: such a
 *  forum has no feed for a thread, so its last page is read, as a visitor without an account sees it. */
final class VbulletinThreadProvider implements Provider {
    private static final Metadata METADATA = new Metadata("vbulletin_thread", R.string.vbulletin_thread_label, R.string.vbulletin_thread_hint, 300);
    private static final int PER_PAGE = 40;
    // Always the same twenty latest posts rather than the whole page: when a moderator deletes one,
    // the last page can step back, and all its forty posts would be announced as new.
    private static final int WINDOW = 20;
    // Same shape as config_transfer.py and providers/vbulletin_thread.py (desktop).
    private static final Pattern SOURCE = Pattern.compile("((?i:https?)://[^/?#@\\s]+/(?:[^?#\\s]*/)?showthread\\.php)"
            + "\\?(?:[^#\\s]*&)?([tp])=([0-9]{1,10})(?:[&#]\\S*)?");
    private static final Pattern CHARSET = Pattern.compile("charset=[\"']?([A-Za-z0-9_-]+)");
    private static final Pattern TITLE = Pattern.compile("(?s)<title>(.*?)</title>");
    private static final Pattern AUTHOR = Pattern.compile("<div id=\"postmenu_(\\d+)\"[^>]*>");
    private static final Pattern POST = Pattern.compile("<div id=\"post_message_(\\d+)\"[^>]*>");
    private static final Pattern DIV = Pattern.compile("<(/?)div\\b");
    // A quote: a <div> holding a heading, then a table (vBulletin 3; a code block has no table),
    // or a <div class="bbcode_quote"> (vBulletin 4).
    private static final Pattern QUOTE = Pattern.compile("<div\\b[^>]*>(?=\\s*<div class=\"(?:smallfont\"[^>]*>[^<]*</div>\\s*<table\\b|bbcode_quote[ \"]))");
    // The author's name in vBulletin 4: a link, or a <span> for a guest.
    private static final Pattern AUTHOR_V4 = Pattern.compile("(?s)<(a|span)\\b[^>]*\\bclass=\"username[ \"][^>]*>(.*?)</\\1>");
    // vBulletin 4 writes a thread's address in four ways, as the forum chooses:
    // showthread.php?t=7&page=2, showthread.php?7-Title/page2, showthread.php/7-Title/page2
    // and threads/7-Title/page2.
    private static final Pattern THREAD = Pattern.compile("(?:[?&;]t=|\\bthreads/|\\bshowthread\\.php[?/])(\\d+)");
    private static final Pattern PAGE = Pattern.compile("(?:[?&;]page=|/page)(\\d+)");
    private static final Pattern SCRIPT = Pattern.compile("(?s)<script\\b.*?</script>");
    // Tags that do not part words, removed without leaving a space.
    private static final Pattern INLINE = Pattern.compile("(?i)</?(?:a|b|i|u|em|strong|font|span|sub|sup)\\b[^>]*>");

    @Override public Metadata metadata() { return METADATA; }
    @Override public void validateSource(String source) {
        if (!SOURCE.matcher(source).matches()) throw new IllegalArgumentException("thread");
    }

    @Override public List<Entry> fetch(Feed feed, Request request) throws SourceException {
        Matcher source = SOURCE.matcher(feed.url);
        if (!source.matches()) throw new SourceException("parse");
        String forum = source.group(1);
        // Past the last page, vBulletin serves the last one. A post's address wins over that
        // number: it opens the page holding the post.
        String page = read(request, forum + "?" + source.group(2) + "=" + source.group(3), "9999");
        String[] other = neighbour(page, "next");
        // vBulletin 4 forgets pp= when it opens a post's address: its pages do not have the size
        // asked for, nor therefore the same numbers.
        if (other == null && "p".equals(source.group(2))) other = neighbour(page, "prev");
        if (other != null) page = read(request, forum + "?t=" + other[0], "9999");

        List<Entry> entries = posts(page, forum);
        String[] previous = neighbour(page, "prev");
        if (previous != null && entries.size() < WINDOW) {
            entries.addAll(0, posts(read(request, forum + "?t=" + previous[0], previous[1]), forum));
        }
        // vBulletin answers 200 for a thread that is deleted or open to members only.
        if (entries.isEmpty()) throw new SourceException("not_found");
        List<Entry> latest = new ArrayList<>(entries.subList(Math.max(0, entries.size() - WINDOW), entries.size()));
        Collections.reverse(latest); // Newest first, like a feed.
        return latest;
    }

    private static String read(Request request, String thread, String number) throws SourceException {
        byte[] body = request.transport.request(thread + "&pp=" + PER_PAGE + "&page=" + number, "", null, false);
        Matcher declared = CHARSET.matcher(new String(body, StandardCharsets.ISO_8859_1));
        String charset = declared.find() ? declared.group(1) : "ISO-8859-1";
        // Browsers read ISO-8859-1 as windows-1252, and write the posts' curly quotes the same way.
        return new String(body, Charset.forName("ISO-8859-1".equalsIgnoreCase(charset) ? "windows-1252" : charset));
    }

    /** Thread and page numbers of the "prev" or "next" link, null without such a link. */
    private static String[] neighbour(String page, String direction) {
        Matcher link = Pattern.compile("<a\\b[^>]*\\brel=\"" + direction + "\"[^>]*\\bhref=\"([^\"]*)\"").matcher(page);
        if (!link.find()) return null;
        Matcher thread = THREAD.matcher(link.group(1)), number = PAGE.matcher(link.group(1));
        if (!thread.find()) return null;
        return new String[]{thread.group(1), number.find() ? number.group(1) : "1"}; // vBulletin 4 leaves page 1 out.
    }

    private static List<Entry> posts(String page, String forum) {
        Matcher title = TITLE.matcher(page), menu = AUTHOR.matcher(page), post = POST.matcher(page);
        String thread = title.find() ? text(title.group(1)) : "";
        Map<String, String> authors = new HashMap<>();
        while (menu.find()) authors.put(menu.group(1), text(content(page, menu.end())));
        List<Entry> result = new ArrayList<>();
        while (post.find()) {
            String id = post.group(1), message = content(page, post.end()), author = authors.get(id);
            if (author == null || author.isEmpty()) author = authorV4(page, id, post.start());
            // The reply matters, not what it quotes; but a post that is nothing but a quote keeps it.
            String reply = text(withoutQuotes(message));
            result.add(new Entry(id, thread, author.isEmpty() ? "?" : author,
                    forum + "?p=" + id + "#post" + id, reply.isEmpty() ? text(message) : reply, 0));
        }
        return result;
    }

    /** The author of a vBulletin 4 post, named between its start and its text, which begins at {@code end}. */
    private static String authorV4(String page, String id, int end) {
        int start = page.lastIndexOf("id=\"post_" + id + "\"", end);
        if (start < 0) return "";
        Matcher name = AUTHOR_V4.matcher(page).region(start, end);
        return name.find() ? text(name.group(2)) : "";
    }

    /** What a <div> holds, the inner ones included, when its opening tag ends at {@code start}. */
    private static String content(String page, int start) {
        Matcher tag = DIV.matcher(page).region(start, page.length());
        int open = 1;
        while (tag.find()) {
            open += tag.group(1).isEmpty() ? 1 : -1;
            if (open == 0) return page.substring(start, tag.start());
        }
        return page.substring(start);
    }

    private static String withoutQuotes(String message) {
        for (Matcher quote = QUOTE.matcher(message); quote.find(); quote = QUOTE.matcher(message)) {
            int end = quote.end() + content(message, quote.end()).length();
            message = message.substring(0, quote.start()) + message.substring(end);
        }
        return message;
    }

    private static String text(String html) {
        String words = INLINE.matcher(SCRIPT.matcher(html).replaceAll("")).replaceAll("");
        return plain(words.replaceAll("<[^>]*>", " "));
    }
}
