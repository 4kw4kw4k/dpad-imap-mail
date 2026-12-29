# Changelog Mail D-pad

## 1.2.3 (28 décembre 2026)
Adaptation DPI, même principe que S60 Launcher v1.7.45 : densité
effective recalculée depuis la largeur réelle en pixels pour environ
480 dp de large, bornée 120–320 dpi, locale et fontScale conservés.
Même rendu physique à DPI Override 120 ou 240 (540 px → 180 dpi
effectifs), tous écrans et dialogues inclus. Aucun changement
IMAP/SMTP, compte et réglages conservés, installable par-dessus.

## 1.2.2 (23 décembre 2026)
Application déclarée déplaçable sur carte SD (`android:installLocation="auto"`) :
installation interne par défaut, déplacement manuel possible via
Réglages > Applications > Stockage. Aucun autre changement.

## 1.2.1 (19 décembre 2026)
Optimisations sûres RAM/CPU/batterie, interface inchangée
(boutons en bas, cadre vert, icône legacy PNG).
- Alarme 30 min : plus de réarmement à chaque ouverture de l'application
  (le contrôle ne peut plus être repoussé indéfiniment).
- Contrôle périodique : aucun réveil réseau si hors ligne ; STATUS seul
  sans SELECT ; fermeture sans attendre LOGOUT ; niveau de non-lus
  resynchronisé après actualisation manuelle de la réception.
- Littéral IMAP plafonné à 576 Kio en mémoire : un serveur qui ignore la
  lecture partielle ne peut plus faire exploser la RAM, l'excédent est
  lu et jeté, le message reste tronqué à l'affichage comme avant.
- Regex compilées une fois (avant : à chaque ligne IMAP, chaque en-tête,
  chaque partie MIME) ; formateurs de dates réutilisés par thread
  (avant : jusqu'à ~210 constructions par lot de 30 en-têtes).
- SELECT sans STATUS pour ouvrir/déplacer/supprimer/marquer et charger
  les anciens messages : un aller-retour de moins par action.
- Mode sombre mis en cache (avant : SharedPreferences relu à chaque
  accès couleur, plusieurs fois par ligne de liste).
- Écritures des caches d'en-têtes/boîtes hors thread principal,
  sérialisées. TCP_NODELAY sur les sockets IMAP/SMTP.
- Ensembles de domaines fournisseurs créés une fois.

## 1.2.0
Icône legacy PNG pleine taille sans adaptive icon, boutons d'actions en
bas comme Midori D-pad, écran How To, tous fournisseurs IMAP/SMTP
(préréglages, autodétection, réglages manuels).

## 1.1.2 / 1.1.1
Icône enveloppe chat kawaii.

## 1.1.0
Toutes les boîtes (B ou Menu > Boîtes), noms français, non-lus par boîte,
mode sombre assorti à Midori D-pad par défaut, mode clair en option.
