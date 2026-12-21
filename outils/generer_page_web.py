"""
Transforme la page web du module (web/index.html) en un tableau d'octets compressé (gzip)
dans include/page_web.h, que le firmware sert sur http://192.168.4.1.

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

SOURCE = os.path.join(RACINE, "web", "index.html")
CIBLE = os.path.join(RACINE, "include", "page_web.h")


def generer():
    with open(SOURCE, "rb") as f:
        page = f.read()
    compresse = gzip.compress(page, compresslevel=9, mtime=0)
    lignes = []
    for debut in range(0, len(compresse), 20):
        lignes.append("    " + ",".join("0x%02x" % o for o in compresse[debut:debut + 20]) + ",")
    texte = (
        "// Fichier produit par outils/generer_page_web.py à partir de web/index.html : ne pas modifier à la main.\n"
        "#pragma once\n"
        "#include <Arduino.h>\n\n"
        "// Page web compressée (gzip) : %d octets (page d'origine : %d octets).\n"
        "const size_t TAILLE_PAGE_WEB_GZ = %d;\n"
        "const uint8_t PAGE_WEB_GZ[] PROGMEM = {\n%s\n};\n"
    ) % (len(compresse), len(page), len(compresse), "\n".join(lignes))
    ancien = None
    if os.path.exists(CIBLE):
        with open(CIBLE, "r", encoding="utf-8") as f:
            ancien = f.read()
    if ancien != texte:
        with open(CIBLE, "w", encoding="utf-8", newline="\n") as f:
            f.write(texte)
        print("Page web : include/page_web.h régénéré (%d octets compressés)." % len(compresse))


generer()
