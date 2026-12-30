"""New posts in one thread of a vBulletin 3 or 4 forum, such as forum.doom9.org
(3.8) or forum.videohelp.com (4.0).

vBulletin has no feed for a thread. The feed it does have, external.php,
lists the threads of a section, and a thread keeps the same identifier there
from one reply to the next: rss.py, which tells entries apart by that
identifier, would never announce a reply. So the thread itself is read, the
way a visitor without an account sees it.

Source format: the address of the thread (showthread.php?t=187275) or of any
of its posts (showthread.php?p=2053738#post2053738), as the browser shows it.

Only the 20 most recent posts are returned, same tradeoff as the other
providers: plenty for "what's new since last poll", not meant to backfill
the whole thread. vBulletin writes its dates in the forum's own language
("Today, 09:56"), so the entries carry none.
"""
import html
import re
import urllib.request

from .base import Entry

LABEL = "Forum thread (vBulletin)"
SOURCE_HINT = "adresse du fil ou d'un message (ex: https://forum.doom9.org/showthread.php?t=187275)"
DEFAULT_INTERVAL_SECONDS = 300

# Sans pp=, doom9 sert 250 messages par page, soit 1 Mo sur un long fil.
PAR_PAGE = 40
# Toujours les mêmes vingt derniers, et non la page entière : un message effacé
# par un modérateur peut faire reculer la dernière page, et ses quarante
# messages repartiraient tous comme des nouveautés.
FENETRE = 20

# Même forme que config_transfer.py et VbulletinThreadProvider.java (Android).
_SOURCE_RE = re.compile(r"((?i:https?)://[^/?#@\s]+/(?:[^?#\s]*/)?showthread\.php)"
                        r"\?(?:[^#\s]*&)?([tp])=([0-9]{1,10})(?:[&#]\S*)?")
_DIV_RE = re.compile(r"<(/?)div\b")
# Une citation : une <div>, dont le regard en avant (?=...) vérifie qu'elle
# contient un intitulé puis un tableau (vBulletin 3 ; un bloc de code n'a pas de
# tableau), ou une <div class="bbcode_quote"> (vBulletin 4).
_CITATION_RE = re.compile(r'<div\b[^>]*>(?=\s*<div class="(?:smallfont"[^>]*>[^<]*</div>\s*<table\b|bbcode_quote[ "]))')
# Le nom de l'auteur dans vBulletin 4 : un lien, ou un <span> pour un invité.
_AUTEUR_V4_RE = re.compile(r'(?s)<(a|span)\b[^>]*\bclass="username[ "][^>]*>(.*?)</\1>')
# vBulletin 4 écrit l'adresse d'un fil de quatre façons, au choix du forum :
# showthread.php?t=7&page=2, showthread.php?7-Titre/page2,
# showthread.php/7-Titre/page2 et threads/7-Titre/page2.
_FIL_RE = re.compile(r"(?:[?&;]t=|\bthreads/|\bshowthread\.php[?/])(\d+)")
_PAGE_RE = re.compile(r"(?:[?&;]page=|/page)(\d+)")
# Les balises qui ne séparent pas les mots, à retirer sans mettre d'espace.
_EN_LIGNE_RE = re.compile(r"</?(?:a|b|i|u|em|strong|font|span|sub|sup)\b[^>]*>", re.I)


def fetch_entries(source: str) -> list:
    adresse = _SOURCE_RE.fullmatch(source.strip())
    if not adresse:
        raise ValueError(f"source invalide {source!r}, attendu l'adresse d'un fil ou d'un message "
                         "(ex: https://forum.doom9.org/showthread.php?t=187275)")
    forum, champ, numero = adresse.groups()

    # Au-delà du nombre de pages, vBulletin sert la dernière. L'adresse d'un
    # message l'emporte sur ce numéro : elle ouvre la page qui le contient.
    page = _lire(f"{forum}?{champ}={numero}&pp={PAR_PAGE}&page=9999")
    voisine = _page_voisine(page, "next")
    if champ == "p" and not voisine:
        # vBulletin 4 oublie pp= en ouvrant l'adresse d'un message : ses pages
        # n'ont pas la taille demandée, ni donc les mêmes numéros.
        voisine = _page_voisine(page, "prev")
    if voisine:
        page = _lire(f"{forum}?t={voisine[0]}&pp={PAR_PAGE}&page=9999")

    entrees = _messages(page, forum)
    precedente = _page_voisine(page, "prev")
    if precedente and len(entrees) < FENETRE:
        page = _lire(f"{forum}?t={precedente[0]}&pp={PAR_PAGE}&page={precedente[1]}")
        entrees = _messages(page, forum) + entrees
    if not entrees:
        # vBulletin répond 200 pour un fil supprimé ou réservé aux membres.
        raise RuntimeError("aucun message dans cette page : fil introuvable ou reserve aux membres, "
                           "ou forum qui n'est pas un vBulletin 3 ou 4")
    return entrees[-FENETRE:][::-1]  # du plus récent au plus ancien, comme un flux


def _lire(adresse: str) -> str:
    requete = urllib.request.Request(adresse, headers={"User-Agent": "watch2notif"})
    with urllib.request.urlopen(requete, timeout=15) as reponse:
        corps = reponse.read()
    annonce = re.search(rb"charset=[\"']?([A-Za-z0-9_-]+)", corps)
    encodage = annonce.group(1).decode("ascii").lower() if annonce else "iso-8859-1"
    # Les navigateurs lisent ISO-8859-1 comme windows-1252, et écrivent de même
    # les apostrophes et les guillemets courbes des messages.
    return corps.decode("cp1252" if encodage == "iso-8859-1" else encodage, errors="replace")


def _page_voisine(page: str, sens: str):
    """(numéro du fil, numéro de page) du lien « prev » ou « next », None sans ce lien."""
    lien = re.search(rf'<a\b[^>]*\brel="{sens}"[^>]*\bhref="([^"]*)"', page)
    fil = _FIL_RE.search(lien.group(1)) if lien else None
    if not fil:
        return None
    numero = _PAGE_RE.search(lien.group(1))
    return fil.group(1), numero.group(1) if numero else "1"  # vBulletin 4 tait la page 1


def _messages(page: str, forum: str) -> list:
    titre = re.search(r"(?s)<title>(.*?)</title>", page)
    auteurs = {menu.group(1): _texte(_contenu(page, menu.end()))
               for menu in re.finditer(r'<div id="postmenu_(\d+)"[^>]*>', page)}
    entrees = []
    for debut in re.finditer(r'<div id="post_message_(\d+)"[^>]*>', page):
        numero, message = debut.group(1), _contenu(page, debut.end())
        entrees.append(Entry(
            id=numero,
            title=_texte(titre.group(1)) if titre else "",
            author=auteurs.get(numero) or _auteur_v4(page, numero, debut.start()) or "?",
            link=f"{forum}?p={numero}#post{numero}",
            # La réponse compte, pas ce qu'elle cite ; mais un message qui
            # n'est qu'une citation la garde, plutôt que de rester vide.
            summary=_texte(_sans_citations(message)) or _texte(message),
        ))
    return entrees


def _auteur_v4(page: str, numero: str, fin: int) -> str:
    """L'auteur d'un message de vBulletin 4, nommé entre le début du message et
    son texte, qui commence à `fin`."""
    debut = page.rfind(f'id="post_{numero}"', 0, fin)
    nom = _AUTEUR_V4_RE.search(page, debut, fin) if debut >= 0 else None
    return _texte(nom.group(2)) if nom else ""


def _contenu(page: str, debut: int) -> str:
    """Le contenu d'une <div> dont la balise ouvrante finit en `debut`, les <div>
    qu'elle renferme comprises."""
    ouvertes = 1
    for balise in _DIV_RE.finditer(page, debut):
        ouvertes += -1 if balise.group(1) else 1
        if not ouvertes:
            return page[debut:balise.start()]
    return page[debut:]


def _sans_citations(message: str) -> str:
    while citation := _CITATION_RE.search(message):
        fin = citation.end() + len(_contenu(message, citation.end()))
        message = message[:citation.start()] + message[fin:]
    return message


def _texte(morceau: str) -> str:
    morceau = re.sub(r"(?s)<script\b.*?</script>", "", morceau)
    morceau = re.sub(r"<[^>]*>", " ", _EN_LIGNE_RE.sub("", morceau))
    return " ".join(html.unescape(morceau).split())
