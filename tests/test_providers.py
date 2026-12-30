"""Providers desktop alignes sur leurs jumeaux Android (providers/ et
android/.../*Provider.java). Aucun appel reseau : la reponse est simulee."""
import io
import json
import unittest
from pathlib import Path
from unittest import mock

import config_transfer
from providers import (github_comments, github_discussion, github_forks, github_issues, vbulletin_thread,
                       youtube_comments)


class ReponseSimulee:
    def __init__(self, donnees):
        self._corps = json.dumps(donnees).encode("utf-8")

    def read(self):
        return self._corps

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class DiscussionGitHub(unittest.TestCase):
    def test_demande_les_commentaires_les_plus_recents(self):
        # Une connexion GraphQL va du plus ancien au plus recent : first: 100
        # figeait la surveillance sur les 100 premiers commentaires d'un long fil.
        requetes = []

        def ouvrir(requete, timeout=None):
            requetes.append(json.loads(requete.data))
            return ReponseSimulee({"data": {"repository": {"discussion": {
                "title": "Fil", "comments": {"nodes": [{
                    "id": "C1", "databaseId": 1, "url": "https://github.com/o/r/discussions/1#c1",
                    "bodyText": "texte", "createdAt": "2026-10-01T00:00:00Z", "author": {"login": "a"},
                    "replies": {"nodes": []}}]}}}}})

        with mock.patch.dict("os.environ", {"GITHUB_TOKEN": "t"}), \
                mock.patch.object(github_discussion.urllib.request, "urlopen", side_effect=ouvrir):
            entrees = github_discussion.fetch_entries("o/r#1")
        requete = requetes[0]["query"]
        self.assertIn("comments(last: 100)", requete)
        self.assertIn("replies(last: 100)", requete)
        self.assertNotIn("first:", requete)
        self.assertEqual([e.id for e in entrees], ["1"])


class TexteEntier(unittest.TestCase):
    def test_le_filtre_ia_recoit_tout_le_texte(self):
        # notify() coupe pour l'affichage ; le filtre IA en lit jusqu'a TEXTE_MAX.
        long = "mot " * 200
        commentaire = {"id": "Ugx", "snippet": {"textOriginal": long, "authorDisplayName": "a",
                                                "publishedAt": "2026-10-01T00:00:00Z"}}
        noeud = {"id": "C1", "databaseId": 1, "url": "u", "bodyText": long,
                 "createdAt": "2026-10-01T00:00:00Z", "author": {"login": "a"}}
        for entree in (youtube_comments._to_entry(commentaire, "6rNqLI9K8Tc", "Video"),
                       github_discussion._to_entry(noeud, "Fil")):
            self.assertEqual(entree.get("summary"), long.strip())


class VideoYouTube(unittest.TestCase):
    def test_toute_url_acceptee_a_l_import_est_comprise(self):
        for url in ("https://www.youtube.com/watch?v=6rNqLI9K8Tc",
                    "https://www.youtube.com/watch?feature=share&v=6rNqLI9K8Tc&t=10",
                    "https://youtu.be/6rNqLI9K8Tc",
                    "https://www.youtube.com/embed/6rNqLI9K8Tc",
                    "https://www.youtube.com/shorts/6rNqLI9K8Tc",
                    "https://www.youtube.com/live/6rNqLI9K8Tc?si=x",
                    "6rNqLI9K8Tc"):
            with self.subTest(url=url):
                # Le format de transfert l'accepte : le provider doit le lire.
                config_transfer.portable_config({"feeds": [{"kind": "youtube_comments", "url": url}]})
                self.assertEqual(youtube_comments._extract_video_id(url), "6rNqLI9K8Tc")

    def test_un_identifiant_trop_long_est_refuse(self):
        with self.assertRaises(ValueError):
            youtube_comments._extract_video_id("https://www.youtube.com/watch?v=6rNqLI9K8TcXX")


class CommentairesGitHub(unittest.TestCase):
    # Jumeau de ProvidersTest.githubCommentsSkipTheOwnerAndBotsAndNameTheIssue.
    def test_ni_le_proprietaire_ni_les_robots_et_le_numero_de_l_issue(self):
        issues = "https://api.github.com/repos/nico579/watch2notif/issues/"
        donnees = [
            {"id": 11, "user": {"login": "MCas86", "type": "User"}, "issue_url": issues + "40",
             "html_url": "h", "body": "b", "created_at": "2026-10-17T15:11:11Z"},
            {"id": 12, "user": {"login": "Nico579", "type": "User"}, "issue_url": issues + "40"},
            {"id": 13, "user": {"login": "dependabot[bot]", "type": "Bot"}, "issue_url": issues + "41"},
            {"id": 14, "user": None, "issue_url": issues + "7"},
        ]
        requetes = []

        def ouvrir(requete, timeout=None):
            requetes.append(requete.full_url)
            return ReponseSimulee(donnees)

        with mock.patch.object(github_issues.urllib.request, "urlopen", side_effect=ouvrir):
            entrees = github_comments.fetch_entries("nico579/watch2notif")
        self.assertEqual([(e.id, e.get("title"), e.get("author")) for e in entrees],
                         [("11", "#40", "MCas86"), ("14", "#7", "?")])
        self.assertIn("/repos/nico579/watch2notif/issues/comments?sort=created&direction=desc", requetes[0])


class ForksGitHub(unittest.TestCase):
    # Jumeau de ProvidersTest.githubForksMakeANewEntryForEachPush.
    def test_chaque_poussee_fait_une_entree_nouvelle(self):
        fork = {"full_name": "TruncatedPi/blink2video_noModule", "owner": {"login": "TruncatedPi"},
                "html_url": "h", "description": None}

        def lire(pousse):
            with mock.patch.object(github_issues.urllib.request, "urlopen",
                                   return_value=ReponseSimulee([dict(fork, pushed_at=pousse)])):
                return github_forks.fetch_entries("nico579/blink2video")[0]

        premiere, suivante = lire("2026-10-10T01:34:03Z"), lire("2026-10-12T08:00:00Z")
        self.assertEqual(premiere.id, "TruncatedPi/blink2video_noModule@2026-10-10T01:34:03Z")
        self.assertNotEqual(premiere.id, suivante.id)
        self.assertEqual((premiere.get("author"), premiere.get("summary")), ("TruncatedPi", ""))


class FilVBulletin(unittest.TestCase):
    # Jumeau de ProvidersTest.vbulletin* : même page, mêmes attentes.
    FORUM = "https://forum.example.org/showthread.php"
    PAGE = (Path(__file__).parent / "fixtures/vbulletin_thread.html").read_text(encoding="utf-8")
    # Le même fil, dans le balisage de vBulletin 4.
    PAGE_V4 = (Path(__file__).parent / "fixtures/vbulletin4_thread.html").read_text(encoding="utf-8")

    def lire(self, source, *pages):
        """Les entrées de `source`, et les adresses lues ; `pages` répond dans l'ordre."""
        adresses, reponses = [], iter(pages)

        def ouvrir(requete, timeout=None):
            adresses.append(requete.full_url)
            return io.BytesIO(next(reponses).encode("cp1252"))

        with mock.patch.object(vbulletin_thread.urllib.request, "urlopen", side_effect=ouvrir):
            return vbulletin_thread.fetch_entries(source), adresses

    @staticmethod
    def page(premier, dernier, **liens):
        """Une page réduite aux messages `premier` à `dernier`, et à ses liens prev et next."""
        return "".join(f'<a rel="{sens}" class="smallfont" href="showthread.php?s=0a&amp;t=7&amp;pp=40&amp;page={n}">'
                       for sens, n in liens.items()) + "".join(
            f'<div id="postmenu_{n}">Alice</div><div id="post_message_{n}">Message {n}</div>'
            for n in range(premier, dernier + 1))

    def test_un_message_fait_une_entree_sans_ce_qu_il_cite(self):
        # Le message 103 n'est qu'une citation : il la garde, intitulé compris (vBulletin 3).
        for version, page, cite in (3, self.PAGE, "Quote: Nearer 170, I’d say."), (4, self.PAGE_V4, "Nearer 170, I’d say."):
            with self.subTest(vbulletin=version):
                self.verifier_le_fil(page, cite)

    def verifier_le_fil(self, page, cite):
        entrees, adresses = self.lire(self.FORUM + "?t=7", page)
        self.assertEqual(adresses, [self.FORUM + "?t=7&pp=40&page=9999"])
        self.assertEqual([(e.id, e.get("author"), e.get("summary")) for e in entrees], [
            ("103", "A guest", cite),
            ("102", "Bob O’Neil", "A cast iron, red hot. no torch no smoke Nearer 170, I’d say."),
            ("101", "Alice", "Hello, The sugar won’t caramelize below 160 °C. I use: "
                             "Code: torch --distance 10cm <div> --time 30s What do “you” do?")])
        self.assertEqual({e.get("title") for e in entrees}, {"Crème brûlée & caramel - Cooking Forum"})
        self.assertEqual(entrees[0].get("link"), self.FORUM + "?p=103#post103")

    def test_l_adresse_d_un_message_mene_a_la_fin_du_fil(self):
        entrees, adresses = self.lire(self.FORUM + "?p=130#post130",
                                      self.page(101, 140, next=2), self.page(141, 165, prev=1))
        self.assertEqual(adresses, [self.FORUM + "?p=130&pp=40&page=9999", self.FORUM + "?t=7&pp=40&page=9999"])
        self.assertEqual((entrees[0].id, entrees[-1].id), ("165", "146"))

    def test_une_derniere_page_courte_est_completee_par_la_precedente(self):
        # Sans cela, une réponse tombée en bas de la page 2 juste avant que la
        # page 3 ne s'ouvre ne serait jamais signalée.
        entrees, adresses = self.lire(self.FORUM + "?t=7", self.page(181, 181, prev=2), self.page(141, 180, prev=1, next=3))
        self.assertEqual(adresses[1:], [self.FORUM + "?t=7&pp=40&page=2"])
        self.assertEqual([e.id for e in entrees], [str(n) for n in range(181, 161, -1)])

    def test_les_adresses_de_page_de_vbulletin_4(self):
        for debut in ("threads/7-Un-titre-de-2026", "showthread.php?7-Un-titre", "showthread.php/7-Un-titre"):
            # Le lien vers la page 1 n'en donne pas le numéro.
            for chemin, numero in ((debut + "/page2?s=0a&amp;pp=40", 2), (debut + "?s=0a&amp;pp=40", 1)):
                with self.subTest(chemin=chemin):
                    lien = f'<a rel="prev" href="{chemin}" title="Prev Page - Results 1 to 40 of 41">'
                    entrees, adresses = self.lire(self.FORUM + "?t=7", lien + self.page(181, 181), self.page(141, 180))
                    self.assertEqual(adresses[1:], [self.FORUM + f"?t=7&pp=40&page={numero}"])
                    self.assertEqual(entrees[-1].id, "162")

    def test_l_adresse_d_un_message_ne_fixe_pas_la_taille_des_pages(self):
        # vBulletin 4 ouvre celle-ci par pages de 20 : sa page 2 n'est pas celle de pp=40.
        lien = '<a rel="prev" href="threads/7-Un-titre/page2?s=0a">'
        entrees, adresses = self.lire(self.FORUM + "?p=145", lien + self.page(141, 145),
                                      self.page(141, 145, prev=1), self.page(101, 140))
        self.assertEqual(adresses[1:], [self.FORUM + "?t=7&pp=40&page=9999", self.FORUM + "?t=7&pp=40&page=1"])
        self.assertEqual([e.id for e in entrees], [str(n) for n in range(145, 125, -1)])

    def test_un_message_efface_n_en_ramene_qu_un_ancien(self):
        # La fenêtre recule d'un message, jamais d'une page.
        avant, _ = self.lire(self.FORUM + "?t=7", self.page(141, 160, prev=1))
        apres, _ = self.lire(self.FORUM + "?t=7", self.page(141, 159, prev=1), self.page(101, 140, next=2))
        self.assertEqual({e.id for e in apres} - {e.id for e in avant}, {"140"})

    def test_une_page_sans_message_est_une_erreur(self):
        # vBulletin répond 200 pour un fil supprimé : une source muette passerait inaperçue.
        with self.assertRaises(RuntimeError):
            self.lire(self.FORUM + "?t=7", "<title>vBulletin Message</title>No Thread specified.")

    def test_les_memes_adresses_a_l_import_et_a_la_lecture(self):
        for query, valable in (("?t=187275", True), ("?p=2053738#post2053738", True), ("?p=2053738&postcount=2", True),
                               ("?s=0a1b&t=187275&page=3", True), ("?goto=newpost&t=187275", True),
                               ("", False), ("?t=", False), ("?t=abc", False), ("?forumid=82", False), ("?t=1 2", False)):
            source = "https://forum.doom9.org/showthread.php" + query
            with self.subTest(source=source):
                self.verifier(source, valable)
        for source, valable in (("http://example.org/forum/showthread.php?t=1", True),
                                ("HTTPS://example.org/showthread.php?t=1", True),
                                ("https://example.org/forumdisplay.php?t=1", False),
                                ("https://example.org/?x=showthread.php?t=1", False),
                                ("https://moi:secret@example.org/showthread.php?t=1", False),
                                ("file:///showthread.php?t=1", False)):
            with self.subTest(source=source):
                self.verifier(source, valable)

    def verifier(self, source, valable):
        transfert = {"feeds": [{"kind": "vbulletin_thread", "url": source}]}
        if valable:
            ligne = config_transfer.portable_config(transfert)["feeds"][0]
            self.assertEqual((ligne["url"], ligne["interval_seconds"]), (source, 300))
            self.assertEqual(len(self.lire(source, self.PAGE)[0]), 3)
        else:
            with self.assertRaises(ValueError):
                config_transfer.portable_config(transfert)
            with self.assertRaises(ValueError):
                self.lire(source, self.PAGE)


class TransfertDesNouvellesSources(unittest.TestCase):
    def test_un_depot_et_la_cadence_par_defaut(self):
        for kind, defaut in (("github_comments", 300), ("github_forks", 1800)):
            with self.subTest(kind=kind):
                ligne = config_transfer.portable_config(
                    {"feeds": [{"kind": kind, "url": "nico579/blink2video"}]})["feeds"][0]
                self.assertEqual((ligne["kind"], ligne["interval_seconds"]), (kind, defaut))
                with self.assertRaises(ValueError):
                    config_transfer.portable_config({"feeds": [{"kind": kind, "url": "https://example.org"}]})


if __name__ == "__main__":
    unittest.main()
