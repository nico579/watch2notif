package io.github.nico579.watch2notif;

import android.app.Application;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static io.github.nico579.watch2notif.Models.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class ProvidersTest {
    private Providers provider(String document) {
        return new Providers(RuntimeEnvironment.getApplication(), (url, token, body, api) -> document.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void rssReadsGuidHtmlAuthorAndDateWithoutMediaTitleClobbering() throws Exception {
        String document = "<rss xmlns:dc='http://purl.org/dc/elements/1.1/' xmlns:media='http://search.yahoo.com/mrss/'><channel><item>"
                + "<guid>one</guid><title>Actual title</title><media:title>Wrong title</media:title><dc:creator>Alice</dc:creator>"
                + "<link>/article</link><description><![CDATA[<p>Hello &amp; welcome</p>]]></description><pubDate>Wed, 07 Oct 2026 12:00:00 +0000</pubDate></item></channel></rss>";
        Entry entry = provider(document).rss(document.getBytes(StandardCharsets.UTF_8), "https://example.org/feed").get(0);
        assertEquals("one", entry.id); assertEquals("Actual title", entry.title); assertEquals("Alice", entry.author);
        assertEquals("Hello & welcome", entry.summary); assertEquals("https://example.org/article", entry.link); assertTrue(entry.created > 0);
    }

    @Test public void atomResolvesXmlBaseAndUsesAuthorNameAndFallbackId() throws Exception {
        String document = "<feed xmlns='http://www.w3.org/2005/Atom' xml:base='https://example.org/articles/'><entry><title>Hello</title>"
                + "<author><name>Bob</name></author><link rel='self' href='api'/><link href='one'/><summary>Text</summary>"
                + "<published>2026-10-08T10:00:00Z</published></entry></feed>";
        Entry entry = provider(document).rss(document.getBytes(StandardCharsets.UTF_8), "https://example.org/feed").get(0);
        assertEquals("Bob", entry.author); assertEquals("https://example.org/articles/one", entry.link); assertEquals(entry.link, entry.id);
    }

    @Test public void malformedHtmlAndEntityDocumentsAreRejected() {
        for (String document : new String[]{"<html><body>not a feed</body></html>", "<rss><channel>",
                "<!DOCTYPE rss [<!ENTITY secret SYSTEM 'file:///etc/passwd'>]><rss><channel><item><description>&secret;</description></item></channel></rss>"}) {
            try { provider(document).rss(document.getBytes(StandardCharsets.UTF_8), "https://example.org/feed"); fail(document); }
            catch (SourceException expected) { assertEquals("parse", expected.code); }
        }
    }

    @Test public void githubIssuesExcludePullRequestsAndTolerateDeletedAuthors() throws Exception {
        String json = "[{\"id\":1,\"title\":\"Issue\",\"user\":null,\"body\":null},{\"id\":2,\"pull_request\":{}}]";
        List<Entry> entries = provider(json).fetch(new Feed("g", "GitHub", "github_issues", "nico579/watch2notif", 300, true), "", "");
        assertEquals(1, entries.size()); assertEquals("?", entries.get(0).author); assertEquals("1", entries.get(0).id);
    }

    @Test public void githubCommentsSkipTheOwnerAndBotsAndNameTheIssue() throws Exception {
        String issues = "https://api.github.com/repos/nico579/watch2notif/issues/";
        String json = "[{\"id\":11,\"user\":{\"login\":\"MCas86\",\"type\":\"User\"},\"issue_url\":\"" + issues + "40\",\"html_url\":\"h\",\"body\":\"b\"},"
                + "{\"id\":12,\"user\":{\"login\":\"Nico579\",\"type\":\"User\"},\"issue_url\":\"" + issues + "40\"},"
                + "{\"id\":13,\"user\":{\"login\":\"dependabot[bot]\",\"type\":\"Bot\"},\"issue_url\":\"" + issues + "41\"},"
                + "{\"id\":14,\"user\":null,\"issue_url\":\"" + issues + "7\"}]";
        List<Entry> entries = provider(json).fetch(new Feed("c", "GitHub", "github_comments", "nico579/watch2notif", 300, true), "", "");
        assertEquals(2, entries.size());
        assertEquals("11", entries.get(0).id); assertEquals("#40", entries.get(0).title); assertEquals("MCas86", entries.get(0).author);
        assertEquals("#7", entries.get(1).title); assertEquals("?", entries.get(1).author);
    }

    @Test public void githubForksMakeANewEntryForEachPush() throws Exception {
        String json = "[{\"full_name\":\"TruncatedPi/blink2video_noModule\",\"pushed_at\":\"2026-10-10T01:34:03Z\","
                + "\"owner\":{\"login\":\"TruncatedPi\"},\"html_url\":\"h\",\"description\":null}]";
        Feed feed = new Feed("f", "GitHub", "github_forks", "nico579/blink2video", 1800, true);
        Entry first = provider(json).fetch(feed, "", "").get(0);
        Entry later = provider(json.replace("2026-10-10T01:34:03Z", "2026-10-12T08:00:00Z")).fetch(feed, "", "").get(0);
        assertEquals("TruncatedPi/blink2video_noModule@2026-10-10T01:34:03Z", first.id);
        assertNotEquals(first.id, later.id); assertTrue(later.created > first.created);
        assertEquals("TruncatedPi", first.author); assertEquals("", first.summary);
    }

    @Test public void discussionRepliesKeepDistinctNodeIdsWhenDatabaseIdsAreNull() throws Exception {
        String json = "{\"data\":{\"repository\":{\"discussion\":{\"title\":\"D\",\"comments\":{\"nodes\":[{\"id\":\"C1\",\"databaseId\":null,\"author\":null,\"replies\":{\"nodes\":[{\"id\":\"R1\",\"databaseId\":null,\"author\":null}]}}]}}}}}";
        List<Entry> entries = provider(json).fetch(new Feed("d", "Discussion", "github_discussion", "nico579/watch2notif#1", 300, true), "test", "");
        assertEquals("C1", entries.get(0).id); assertEquals("R1", entries.get(1).id);
    }

    @Test public void anonymousSponsorsRemainDistinct() throws Exception {
        String json = "{\"data\":{\"user\":{\"sponsorshipsAsMaintainer\":{\"nodes\":[{\"id\":\"s1\",\"sponsorEntity\":null,\"tier\":null},{\"id\":\"s2\",\"sponsorEntity\":null,\"tier\":null}]}}}}";
        List<Entry> entries = provider(json).fetch(new Feed("s", "Sponsors", "github_sponsors", "nico579", 1800, true), "test", "");
        assertEquals(2, entries.size()); assertNotEquals(entries.get(0).id, entries.get(1).id);
    }

    @Test public void youtubeParsesCommonUrlsAndRejectsUnrelatedHosts() {
        for (String url : new String[]{"dQw4w9WgXcQ", "https://youtu.be/dQw4w9WgXcQ?t=2", "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://youtube.com/shorts/dQw4w9WgXcQ"}) assertEquals("dQw4w9WgXcQ", videoId(url));
        try { videoId("https://evil.example/watch?v=dQw4w9WgXcQ"); fail(); } catch (IllegalArgumentException expected) { }
    }

    private static final String FORUM = "https://forum.example.org/showthread.php";

    /** The entries of one source; {@code pages} answers in turn, in windows-1252 like a real forum. */
    private List<Entry> thread(String source, List<String> asked, String... pages) throws SourceException {
        return new Providers(RuntimeEnvironment.getApplication(), (url, token, body, api) -> {
            asked.add(url);
            return pages[asked.size() - 1].getBytes(Charset.forName("windows-1252"));
        }).fetch(new Feed("v", "Forum", "vbulletin_thread", source, 300, true), "", "");
    }

    /** A page cut down to its posts, and to one link: "prev 2" or "next 2". */
    private String page(int first, int last, String link) {
        StringBuilder html = new StringBuilder();
        if (!link.isEmpty()) html.append("<a rel=\"").append(link.split(" ")[0]).append("\" href=\"showthread.php?s=0a&amp;t=7&amp;pp=40&amp;page=")
                .append(link.split(" ")[1]).append("\">");
        for (int id = first; id <= last; id++) html.append("<div id=\"postmenu_").append(id).append("\">Alice</div><div id=\"post_message_")
                .append(id).append("\">Message ").append(id).append("</div>");
        return html.toString();
    }

    @Test public void vbulletinPostsBecomeEntriesWithoutWhatTheyQuote() throws Exception {
        // Post 103 is nothing but a quote: it keeps it, heading included (vBulletin 3).
        checkThread("/vbulletin_thread.html", "Quote: Nearer 170, I’d say.");
        checkThread("/vbulletin4_thread.html", "Nearer 170, I’d say.");
    }

    private void checkThread(String resource, String quoted) throws Exception {
        String document;
        try (InputStream input = getClass().getResourceAsStream(resource)) {
            document = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        List<String> asked = new ArrayList<>();
        List<Entry> entries = thread(FORUM + "?t=7", asked, document);
        assertEquals(List.of(FORUM + "?t=7&pp=40&page=9999"), asked); assertEquals(3, entries.size());
        String[][] expected = {{"103", "A guest", quoted},
                {"102", "Bob O’Neil", "A cast iron, red hot. no torch no smoke Nearer 170, I’d say."},
                {"101", "Alice", "Hello, The sugar won’t caramelize below 160 °C. I use: "
                        + "Code: torch --distance 10cm <div> --time 30s What do “you” do?"}};
        for (int i = 0; i < expected.length; i++) {
            Entry entry = entries.get(i);
            assertArrayEquals(expected[i], new String[]{entry.id, entry.author, entry.summary});
            assertEquals("Crème brûlée & caramel - Cooking Forum", entry.title);
        }
        assertEquals(FORUM + "?p=103#post103", entries.get(0).link);
    }

    @Test public void vbulletinPostAddressLeadsToTheEndOfTheThread() throws Exception {
        List<String> asked = new ArrayList<>();
        List<Entry> entries = thread(FORUM + "?p=130#post130", asked, page(101, 140, "next 2"), page(141, 165, "prev 1"));
        assertEquals(List.of(FORUM + "?p=130&pp=40&page=9999", FORUM + "?t=7&pp=40&page=9999"), asked);
        assertEquals(20, entries.size()); assertEquals("165", entries.get(0).id); assertEquals("146", entries.get(19).id);
    }

    @Test public void vbulletinShortLastPageIsCompletedByThePreviousOne() throws Exception {
        List<String> asked = new ArrayList<>();
        List<Entry> entries = thread(FORUM + "?t=7", asked, page(181, 181, "prev 2"), page(141, 180, "prev 1"));
        assertEquals(FORUM + "?t=7&pp=40&page=2", asked.get(1)); assertEquals(20, entries.size());
        for (int i = 0; i < 20; i++) assertEquals(String.valueOf(181 - i), entries.get(i).id);
    }

    @Test public void vbulletin4PageAddressesAreFollowed() throws Exception {
        for (String start : new String[]{"threads/7-A-title-of-2026", "showthread.php?7-A-title", "showthread.php/7-A-title"}) {
            // The link to page 1 does not give its number.
            for (String[] end : new String[][]{{"/page2?s=0a&amp;pp=40", "2"}, {"?s=0a&amp;pp=40", "1"}}) {
                List<String> asked = new ArrayList<>();
                String link = "<a rel=\"prev\" href=\"" + start + end[0] + "\" title=\"Prev Page - Results 1 to 40 of 41\">";
                List<Entry> entries = thread(FORUM + "?t=7", asked, link + page(181, 181, ""), page(141, 180, ""));
                assertEquals(FORUM + "?t=7&pp=40&page=" + end[1], asked.get(1)); assertEquals("162", entries.get(19).id);
            }
        }
    }

    @Test public void vbulletinPostAddressDoesNotSetThePageSize() throws Exception {
        // vBulletin 4 opens this one by pages of 20: its page 2 is not that of pp=40.
        List<String> asked = new ArrayList<>();
        List<Entry> entries = thread(FORUM + "?p=145", asked, "<a rel=\"prev\" href=\"threads/7-A-title/page2?s=0a\">" + page(141, 145, ""),
                page(141, 145, "prev 1"), page(101, 140, ""));
        assertEquals(List.of(FORUM + "?p=145&pp=40&page=9999", FORUM + "?t=7&pp=40&page=9999", FORUM + "?t=7&pp=40&page=1"), asked);
        assertEquals(20, entries.size()); assertEquals("145", entries.get(0).id); assertEquals("126", entries.get(19).id);
    }

    @Test public void vbulletinDeletedPostBringsBackOneOlderPostNotAWholePage() throws Exception {
        Set<String> before = new HashSet<>(), after = new HashSet<>();
        for (Entry entry : thread(FORUM + "?t=7", new ArrayList<>(), page(141, 160, "prev 1"))) before.add(entry.id);
        for (Entry entry : thread(FORUM + "?t=7", new ArrayList<>(), page(141, 159, "prev 1"), page(101, 140, "next 2"))) after.add(entry.id);
        after.removeAll(before); assertEquals(Set.of("140"), after);
    }

    @Test public void vbulletinPageWithoutPostsIsReportedInsteadOfStayingSilent() {
        try { thread(FORUM + "?t=7", new ArrayList<>(), "<title>vBulletin Message</title>No Thread specified."); fail(); }
        catch (SourceException expected) { assertEquals("not_found", expected.code); }
    }

    @Test public void vbulletinAcceptsThreadAndPostAddressesOnly() {
        Provider provider = ProviderRegistry.BUILTINS.require("vbulletin_thread");
        for (String source : new String[]{FORUM + "?t=187275", FORUM + "?p=2053738#post2053738", FORUM + "?p=2053738&postcount=2",
                FORUM + "?s=0a1b&t=187275&page=3", FORUM + "?goto=newpost&t=187275", "http://example.org/forum/showthread.php?t=1",
                "HTTPS://example.org/showthread.php?t=1"}) provider.validateSource(source);
        for (String source : new String[]{FORUM, FORUM + "?t=", FORUM + "?t=abc", FORUM + "?forumid=82", FORUM + "?t=1 2",
                "https://example.org/forumdisplay.php?t=1", "https://example.org/?x=showthread.php?t=1",
                "https://moi:secret@example.org/showthread.php?t=1", "file:///showthread.php?t=1"}) {
            try { provider.validateSource(source); fail(source); } catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void missingProviderKeysNeverIssueRequests() {
        Providers providers = new Providers(RuntimeEnvironment.getApplication(), (u, t, b, a) -> { fail(); return null; });
        try { providers.fetch(new Feed("d", "D", "github_discussion", "nico579/watch2notif#1", 300, true), "", ""); fail(); }
        catch (SourceException expected) { assertEquals("github_token", expected.code); }
    }

    @Test public void verdictParserRejectsNonBooleanDecisions() throws Exception {
        assertFalse(AiFilter.parseVerdict("```json\n{\"pertinent\":false,\"raison\":\"noise\"}\n```").relevant);
        for (String text : new String[]{"yes", "{\"pertinent\":\"false\"}", "{\"raison\":\"no verdict\"}"}) {
            try { AiFilter.parseVerdict(text); fail(); } catch (SourceException expected) { }
        }
    }

    @Test public void aiFilterUsesHaiku55AtLowEffortAndSkipsLeadingThinkingBlocks() throws Exception {
        String[] sent = new String[1];
        AiFilter filter = new AiFilter((url, key, body, api) -> {
            sent[0] = body;
            return ("{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"s\"},"
                    + "{\"type\":\"text\",\"text\":\"{\\\"pertinent\\\":true,\\\"raison\\\":\\\"ok\\\"}\"}]}").getBytes(StandardCharsets.UTF_8);
        });
        AiFilter.Verdict verdict = filter.judge("rule", new Entry("1", "Title", "a", "", "Body", 0), "key");
        assertTrue(verdict.relevant); assertEquals("ok", verdict.reason);
        org.json.JSONObject payload = new org.json.JSONObject(sent[0]);
        assertEquals("claude-haiku-5-5", payload.getString("model"));
        assertEquals("low", payload.getJSONObject("output_config").getString("effort"));
        assertTrue(payload.getInt("max_tokens") >= 1024);
        // Rejected with a 400 by Haiku 5.5: a thinking budget and sampling parameters.
        assertFalse(payload.has("thinking")); assertFalse(payload.has("temperature"));
    }

    @Test public void aiFilterReportsARefusalInsteadOfAParseError() throws Exception {
        AiFilter filter = new AiFilter((url, key, body, api) ->
                "{\"stop_reason\":\"refusal\",\"stop_details\":{\"category\":\"cyber\"},\"content\":[]}".getBytes(StandardCharsets.UTF_8));
        try { filter.judge("rule", new Entry("1", "Title", "a", "", "Body", 0), "key"); fail(); }
        catch (SourceException expected) { assertEquals("refusal", expected.code); }
        assertEquals(R.string.error_ai_refusal, SourceException.message("refusal"));
    }
}
