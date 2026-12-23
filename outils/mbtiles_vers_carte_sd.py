"""
Copie les tuiles d'un fichier .mbtiles (cartes « raster » en PNG ou JPEG) dans un dossier
prêt à mettre à la racine de la carte SD du module : cartes/<zoom>/<x>/<y>.png

    python outils/mbtiles_vers_carte_sd.py ma_region.mbtiles E:\\

La page web du module affiche ensuite ces cartes sans Internet (onglet GPS).
Ne prendre que des cartes dont la licence permet l'usage hors ligne.
"""
import os
import sqlite3
import sys


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        sys.exit(1)
    source, racine_sd = sys.argv[1], sys.argv[2]
    base = sqlite3.connect(source)
    nombre = 0
    for zoom, colonne, ligne, image in base.execute("SELECT zoom_level, tile_column, tile_row, tile_data FROM tiles"):
        y = (1 << zoom) - 1 - ligne   # MBTiles numérote les lignes depuis le bas (TMS), la carte depuis le haut
        dossier = os.path.join(racine_sd, "cartes", str(zoom), str(colonne))
        os.makedirs(dossier, exist_ok=True)
        with open(os.path.join(dossier, "%d.png" % y), "wb") as f:
            f.write(image)
        nombre += 1
        if nombre % 1000 == 0:
            print("%d tuiles copiées..." % nombre)
    print("Terminé : %d tuiles dans %s" % (nombre, os.path.join(racine_sd, "cartes")))


if __name__ == "__main__":
    main()
