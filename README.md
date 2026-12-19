# Mail D-pad

Client mail léger tous fournisseurs IMAP/SMTP pour Keitai Android à clavier physique (SHARP A207SH),
sans services Google. IMAP et SMTP en protocole direct, aucune bibliothèque
mail, aucun AndroidX. Préréglages Gmail, Outlook/Hotmail, Yahoo, iCloud,
Orange, Free, SFR et La Poste, autodétection par domaine et réglages manuels
(serveurs, ports, SSL ou STARTTLS, identifiant distinct de l'adresse).

Connexion par mot de passe d'application quand le fournisseur l'exige (Gmail :
16 caractères, validation en deux étapes requise), saisi sur l'appareil et
stocké chiffré AES-GCM via Android Keystore.

Optimisé pour 1 Go de RAM : en-têtes par lots de 30, corps à la demande plafonné
à 512 Kio, pièces jointes non téléchargées, cache local borné (30 en-têtes par boîte),
actualisation périodique inexacte toutes les 30 minutes sans service permanent,
liste recyclée.

Compilation : `./build-apk.sh` (JDK 17, Android SDK 34, kotlinc).

Version 1.1.2 : icône plus kawaii, enveloppe aux bords arrondis, moustaches épaisses et lisibles.

Version 1.1.1 : icône enveloppe à oreilles de chat et museau, d'après l'image fournie par Brice.

Version 1.1.0 : toutes les boîtes Gmail (touche B ou Menu > Boîtes) :
réception, envoyés, brouillons, corbeille, indésirables, tous les messages
et libellés personnalisés, noms français, non-lus par boîte. Mode sombre
assorti à Midori D-pad par défaut, mode clair dans le Menu.

Version 1.2.0 : icône robuste sans adaptive icon (PNG legacy pleine taille,
chat agrandi), boutons d'actions en bas comme Midori D-pad, texte mot de
passe déplacé dans un écran How To, compatible tous fournisseurs IMAP/SMTP
(préréglages Gmail, Outlook, Yahoo, iCloud, Orange, Free, SFR, La Poste,
autodétection par domaine, réglages manuels serveurs/ports/SSL/STARTTLS).

Version 1.2.1 : optimisations RAM/CPU/batterie sans changement d'interface.
Contrôle périodique allégé (pas de réveil réseau hors ligne, STATUS seul
sans SELECT ni LOGOUT, alarme 30 min non réarmée à chaque ouverture),
littéral IMAP plafonné en mémoire (excédent lu et jeté), regex et
formateurs de dates compilés une seule fois, SELECT sans STATUS quand le
compte de non-lus n'est pas affiché, mode sombre mis en cache, écritures
de cache hors thread principal, TCP_NODELAY.

## Licence

MIT, voir `LICENSE`. Icônes PNG fournies en `.b64` (le connecteur de publication ne pousse que du texte) : décoder avec `base64 -d fichier.png.b64 > fichier.png`.
