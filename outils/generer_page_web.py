"""
Transforme la page web du module (web/index.html) et la bibliothèque de carte Leaflet
(web/leaflet/) en tableaux d'octets compressés (gzip) dans include/page_web.h,
que le firmware sert sur http://192.168.4.1.

Lancé tout seul par PlatformIO avant chaque compilation (extra_scripts dans platformio.ini),
ou à la main :  python outils/generer_page_web.py
Le fichier n'est réécrit que si la page a changé.
"""
import gzip
import os

try:
    Import("env")  # noqa: F821  (fourni par PlatformIO)
    RACINE = env.subst("$PROJECT_DIR")  # noqa: F821
except NameError:
    RACINE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

CIBLE = os.path.join(RACINE, "include", "page_web.h")
# (fichier source, nom du tableau en C)
FICHIERS = [
    (os.path.join("web", "index.html"), "PAGE_WEB_GZ"),
    (os.path.join("web", "leaflet", "leaflet.js"), "LEAFLET_JS_GZ"),
    (os.path.join("web", "leaflet", "leaflet.css"), "LEAFLET_CSS_GZ"),
]


def tableau(chemin, nom):
    with open(os.path.join(RACINE, chemin), "rb") as f:
        contenu = f.read()
    compresse = gzip.compress(contenu, compresslevel=9, mtime=0)
    lignes = []
    for debut in range(0, len(compresse), 20):
        lignes.append("    " + ",".join("0x%02x" % o for o in compresse[debut:debut + 20]) + ",")
    return (
        "// %s compressé (gzip) : %d octets (d'origine : %d octets).\n"
        "const size_t TAILLE_%s = %d;\n"
        "const uint8_t %s[] PROGMEM = {\n%s\n};\n\n"
    ) % (chemin.replace(os.sep, "/"), len(compresse), len(contenu), nom, len(compresse), nom, "\n".join(lignes))


def generer():
    texte = (
        "// Fichier produit par outils/generer_page_web.py à partir de web/ : ne pas modifier à la main.\n"
        "#pragma once\n"
        "#include <Arduino.h>\n\n"
    ) + "".join(tableau(chemin, nom) for chemin, nom in FICHIERS)
    ancien = None
    if os.path.exists(CIBLE):
        with open(CIBLE, "r", encoding="utf-8") as f:
            ancien = f.read()
    if ancien != texte:
        with open(CIBLE, "w", encoding="utf-8", newline="\n") as f:
            f.write(texte)
        print("Page web : include/page_web.h régénéré.")


generer()
