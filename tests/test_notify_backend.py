"""Deux notifications Windows, de part et d'autre d'une fermeture de COM."""
import subprocess
import sys
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]

# Dans un processus à part : sans _ouvrir_com(), c'est tout l'interpréteur qui
# tombe. Rien n'est simulé, sinon l'affichage de la bulle.
SCENE = """
import ctypes, sys, threading
sys.path.insert(0, sys.argv[1])
import notify_backend, win11toast
from winrt.windows.data.xml.dom import XmlDocument

win11toast.notify = lambda *args, **kwargs: XmlDocument().load_xml("<toast/>")
ole32 = ctypes.WinDLL("ole32")
ouvert, a_refermer = threading.Event(), threading.Event()


def page_des_reglages():
    ole32.CoInitializeEx(None, 0)
    ouvert.set()
    a_refermer.wait()
    ole32.CoUninitialize()


page = threading.Thread(target=page_des_reglages)
page.start()
ouvert.wait()
notify_backend._notify_windows("titre", "message", "", "watch2notif")
a_refermer.set()
page.join()
notify_backend._notify_windows("titre", "message", "", "watch2notif")
print("deux notifications")
"""


class NotificationWindows(unittest.TestCase):
    @unittest.skipUnless(sys.platform == "win32", "COM : Windows seulement")
    def test_com_referme_par_un_autre_fil_entre_deux_notifications(self):
        resultat = subprocess.run([sys.executable, "-c", SCENE, str(REPO)],
                                  capture_output=True, text=True, timeout=60)
        self.assertEqual(resultat.returncode, 0, resultat.stderr)
        self.assertEqual(resultat.stdout.strip(), "deux notifications")


if __name__ == "__main__":
    unittest.main()
