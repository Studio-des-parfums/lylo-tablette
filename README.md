# Lylo Tablette (Android · Kotlin · Jetpack Compose)

Application Android de Lylo, le parfumeur personnel IA. Elle reprend le parcours du site web
(`lylo-front`). **Un seul code, un seul APK** (branche `master`) pour deux types d'appareils :

| Appareil | Ce qui change |
|---|---|
| **Tablette Android classique** | Parcours Lylo seul (quiz visuel, session vocale avec l'IA) |
| **Robot OrionStar** (modèle OS-R-SG04) | + déplacements, suivi du regard, messages vocaux, accompagnement du visiteur |

Le mode robot se règle avec l'interrupteur **Mode robot** (voir §5).

> Architecture détaillée, écrans, intégrations LiveKit / Google : [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

---

## 1. Prérequis

- **JDK 17** et le **SDK Android** (installé avec Android Studio, ou en ligne de commande).
  Le chemin du SDK est lu dans `local.properties` (`sdk.dir=…`).
- **adb** : livré avec le SDK (`~/Library/Android/sdk/platform-tools/adb`). Les scripts le
  trouvent tout seuls ; pour l'utiliser à la main, ajoute-le au `PATH` ou
  `brew install android-platform-tools`.
- Android Studio n'est **pas** nécessaire : tout se fait en ligne de commande (`make`).

## 2. Configuration — `local.properties`

Fichier **non versionné** à la racine (copie de `local.properties.example`) :

```properties
sdk.dir=/Users/<toi>/Library/Android/sdk
LYLO_API_BASE_URL=https://lylo-back-production-78a9.up.railway.app   # backend visé
LYLO_DEV_MODE=false                                                   # true = données mockées
LYLO_GOOGLE_WEB_CLIENT_ID=…                                           # client OAuth « Web »
LYLO_BRAND=lylo                                                       # lylo | help
```

Ces valeurs sont injectées dans `BuildConfig` au build : **après une modification, il faut
rebuilder l'APK.**

## 3. Builder et installer

```bash
make apk                              # build → APK daté dans dist/
make install ROBOT_IP=192.168.0.56    # build + installation sur l'appareil (Wi-Fi)
make connect ROBOT_IP=192.168.0.56    # teste seulement la connexion (ping + adb)
```

- `make apk` affiche le backend ciblé et la branche, puis dépose
  `dist/lylo-tablet-<branche>-<date>.apk`.
- APK **debug** (signé avec la clé de debug) : installable directement. Le build `release`
  n'a pas de signature configurée.
- Le script est `scripts/build-apk.sh` (le `Makefile` ne fait que l'appeler).

## 4. Se connecter au robot (ou à une tablette) en Wi-Fi

Le Mac et l'appareil doivent être sur le **même réseau Wi-Fi**.

1. **Trouver l'IP** sur l'appareil : *Paramètres → Wi-Fi → réseau connecté → Adresse IP*.
2. **Se connecter** :
   ```bash
   make connect ROBOT_IP=192.168.0.56
   # équivalent manuel :
   ping 192.168.0.56
   adb connect 192.168.0.56:5555
   adb devices          # doit afficher « device »
   ```
3. **Première fois** : `adb devices` affiche `unauthorized` → une fenêtre « Autoriser le
   débogage USB ? » apparaît sur l'appareil : cocher **Toujours autoriser** puis **Autoriser**.
4. Si `adb connect` échoue (`failed to connect`) : le débogage Wi-Fi n'est pas actif ; brancher
   une fois en USB puis `adb tcpip 5555`.

Commandes utiles :

```bash
adb -s 192.168.0.56:5555 exec-out screencap -p > ecran.png          # capture d'écran
adb -s 192.168.0.56:5555 logcat | grep -E "RobotController|VoicePlayer|okhttp"   # logs de l'app
adb -s 192.168.0.56:5555 shell am force-stop com.lylo.tablet        # arrêter l'app
adb -s 192.168.0.56:5555 shell monkey -p com.lylo.tablet -c android.intent.category.LAUNCHER 1   # lancer l'app
```

> L'IP du robot peut changer (redémarrage, autre réseau) : vérifier dans les paramètres Wi-Fi.

---

## 5. Version **sans robot** vs **avec robot**

Une seule application. Deux mécanismes distincts :

- **Interrupteur « Mode robot »** (Configuration du robot, persisté) : active **tous les
  comportements** robot (connexion au SDK, déplacements, regard, audios, accompagnement).
  Par défaut : **activé** si l'appareil est un robot OrionStar, **désactivé** sinon.
- **Corrections d'affichage** (densité 560 dpi, bandeau de la ROM) : liées au **matériel
  détecté** (`Build.MANUFACTURER == "orionstar"`), **pas** à l'interrupteur — couper le mode robot
  sur le robot garde un écran lisible. Code : `robot/RobotMode.kt`.

| | Tablette classique / mode robot coupé | Robot OrionStar, mode robot activé |
|---|---|---|
| Connexion au SDK robot | échoue silencieusement → `RobotController.available = false` | `Robot API connected` |
| Bouton « Emmène-moi » (quiz) | masqué | visible si une salle est configurée |
| « Terminer » | retour à l'accueil | + le robot retourne à sa station de recharge |
| Suivi du regard | — | se tourne vers la personne la plus proche (≤ 1,5 m) |
| Message vocal d'accueil | — | joué quand quelqu'un s'approche (réglable) |
| Audios de fin de quiz | — | explication des boutons, « Je vous y emmène », « Nous y voilà », « Merci » |
| Session vocale | l'IA dit au revoir à la fin | l'IA **propose d'accompagner** le visiteur jusqu'à la salle de création |
| Taille de l'affichage | normale | densité corrigée (l'écran déclare 560 dpi → tout était zoomé ×3,5) — selon le matériel, quel que soit l'interrupteur |

### Configuration du robot (dans l'app)

Connecté avec le compte de l'équipe (`it@sdp-paris.com`), une icône **robot** apparaît dans la
barre du haut de l'accueil → **Configuration du robot** :

- **Mode robot** : en premier ; désactivé, toutes les options ci-dessous sont masquées.
- **Message vocal d'accueil** : activer/couper, fréquence (à chaque passage, toutes les 30 s,
  1 min, 2 min, 5 min).
- **Retour au point de recharge** : renvoie le robot sur sa station.
- **Lieux** : associer chaque salle (ex. *Salle de création*) à un **point de la carte** du
  robot. L'IA annonce le nom de la salle, le robot se rend au point associé.

### Accompagnement en session vocale

1. Au démarrage, la tablette annonce au backend `guide_destination` (« la salle de création »),
   **seulement** si le robot est connecté et que la salle est associée à un point.
2. En fin de parcours, l'IA propose : « Voulez-vous que je vous accompagne jusqu'à la salle
   de création ? »
3. Si oui : l'agent envoie `robot_navigate`, le robot part ; la tablette renvoie
   `robot_arrived` (ou `robot_failed`) et l'IA conclut : « Nous y voilà… cliquez sur Terminer ».

Côté backend : `lylo-back/app/agent/prompts/guide.py` et `agent.py` (`guide_visitor`).

---

## 6. Fichiers propres au robot

| Fichier | Rôle |
|---|---|
| `app/libs/robotservice.jar` | SDK OrionStar (navigation, carte, recharge, vision) |
| `app/build.gradle.kts` | déclare le jar **et Gson** (requis par le SDK, sinon la connexion échoue) |
| `app/src/main/AndroidManifest.xml` | permission `com.ainirobot.coreservice.robotSettingProvider` |
| `app/src/main/java/com/lylo/tablet/robot/RobotMode.kt` | interrupteur « Mode robot » + détection du matériel OrionStar |
| `app/src/main/java/com/lylo/tablet/robot/RobotController.kt` | connexion au SDK, liste des points, navigation, retour à la recharge, suivi du regard |
| `…/robot/RobotDestination.kt` | lieux nommés (*Salle de création*) ↔ point de la carte, noms prononcés par l'IA |
| `…/robot/VoicePlayer.kt` | lecture des audios embarqués (un à la fois) |
| `…/robot/GreetingPlayer.kt` | message d'accueil : activation, fréquence |
| `…/ui/screens/robot/RobotSettingsScreen.kt` | page **Configuration du robot** |
| `…/ui/components/RobotGoButton.kt` | bouton « Emmène-moi » (mode quiz) |
| `…/ui/components/LyloDialog.kt` | modales à la bonne taille sur l'écran du robot |
| `…/MainActivity.kt` | correction de densité + décalage sous le bandeau de la ROM |
| `…/viewmodel/SessionViewModel.kt` | accompagnement vocal : `guide_destination`, `robot_navigate`, `robot_arrived` |
| `app/src/main/assets/audio/` | audios embarqués — convention dans [`assets/audio/README.md`](app/src/main/assets/audio/README.md) |

### Audios

```
app/src/main/assets/audio/<catégorie>/<langue>/<catégorie>_<langue>_<nn>.wav
```

| Catégorie | Quand |
|---|---|
| `greetings` | accueil, quelqu'un s'approche |
| `formula_intro` | quiz : arrivée sur la page pyramide |
| `guide_start` | quiz : clic sur « Emmène-moi » |
| `guide_arrived` | quiz : robot arrivé |
| `goodbye` | quiz : clic sur « Terminer » |

Langues : `fr`, `en`, `es`, `de`, `ar`, `ru` (repli sur `fr`). Plusieurs fichiers dans un
dossier = variante tirée au hasard. Ajouter un audio = déposer le fichier puis `make install`.

---

## 7. Tout lancer en local (front, back, agent, tablette)

Les dépôts sont côte à côte : `lylo-back/`, `lylo-front/`, `lylo-tablet/`.

### Récupérer le code (première fois)

```bash
mkdir Lylo && cd Lylo
git clone https://github.com/Studio-des-parfums/lylo-back.git
git clone https://github.com/Studio-des-parfums/lylo-front.git
git clone https://github.com/Studio-des-parfums/lylo-tablette.git lylo-tablet

# Backend : Python 3.13 + dépendances
cd lylo-back
python3.13 -m venv venv
venv/bin/pip install -r requirements.txt
cp .env.exemple .env        # clés LiveKit, Deepgram, Cartesia, OpenAI, Beyond Presence : à demander à l'équipe
cd ..

# Front web (facultatif pour la tablette)
cd lylo-front && npm install && cd ..   # .env (NEXT_PUBLIC_API_URL…) : à demander à l'équipe

# Tablette
cd lylo-tablet
cp local.properties.example local.properties   # puis compléter (voir §2)
```

Prérequis machine : Docker Desktop (base Postgres), Python 3.13, Node 20+, JDK 17 + SDK
Android (§1). Les fichiers `.env` et `local.properties` ne sont **jamais** versionnés : ils
contiennent des secrets.

### Ordre de lancement pour une démo sur le robot

1. Base : `docker compose … up -d db` (ci-dessous)
2. API hors Docker (ci-dessous)
3. Agent vocal avec `LIVEKIT_AGENT_NAME=lylo-dev` — **un seul** agent à la fois
   (`pgrep -fl "agent.py"` pour vérifier)
4. `make connect ROBOT_IP=…` puis `adb reverse tcp:8000 tcp:8000`
5. `make install ROBOT_IP=…`
6. Dans l'app, compte `it@sdp-paris.com` → icône robot → choisir le lieu de fin de parcours

### Backend + base de données (`lylo-back`)

```bash
cd lylo-back
# Base Postgres locale (Docker, port 5433)
COMPOSE_DISABLE_ENV_FILE=1 docker compose -f docker-compose.local.yml up -d db

# Migrations (une fois, puis à chaque nouvelle migration)
DB_HOST=localhost DB_PORT=5433 DB_USER=lylo DB_PASSWORD=lylo DB_NAME=lylo \
  venv/bin/alembic upgrade head

# API sur http://localhost:8000
DB_HOST=localhost DB_PORT=5433 DB_USER=lylo DB_PASSWORD=lylo DB_NAME=lylo \
LIVEKIT_AGENT_NAME=lylo-dev \
  venv/bin/uvicorn main:app --host 0.0.0.0 --port 8000 --reload
```

> ⚠️ Le `.env` de `lylo-back` pointe vers la base de **prod** : en local, toujours surcharger
> les variables `DB_*` comme ci-dessus.
>
> On lance l'API **hors Docker** : sur Mac, le relais de port de Docker Desktop perd une partie
> des connexions venant d'un autre appareil (tablette/robot) → erreurs `failed to connect`.
> Tout-en-Docker reste possible pour le web seul :
> `COMPOSE_DISABLE_ENV_FILE=1 docker compose -f docker-compose.local.yml up -d --build`.

### Agent vocal (`lylo-back`, 2ᵉ terminal)

```bash
cd lylo-back
LIVEKIT_AGENT_NAME=lylo-dev BACKEND_URL=http://localhost:8000 venv/bin/python agent.py dev
```

`LIVEKIT_AGENT_NAME=lylo-dev` est **indispensable** : le projet LiveKit est partagé avec la
prod ; sans ce nom, une session locale pourrait être prise par l'agent de prod (ou l'inverse).
L'agent ne recharge pas le code tout seul : le relancer après une modification.

### Front web (`lylo-front`, 3ᵉ terminal)

```bash
cd lylo-front
npm install        # première fois
npm run dev        # http://localhost:3000 — backend visé : NEXT_PUBLIC_API_URL dans .env
```

### Tablette / robot sur le backend local

L'appareil ne peut pas joindre `localhost` du Mac. Le plus fiable : **`adb reverse`** (le
backend passe par la connexion adb, pas par le Wi-Fi).

```bash
adb -s 192.168.0.56:5555 reverse tcp:8000 tcp:8000
```

Puis, **temporairement** (à ne pas commiter) :

1. `local.properties` : `LYLO_API_BASE_URL=http://127.0.0.1:8000`
2. `app/src/main/res/xml/network_security_config.xml` : autoriser le HTTP vers `127.0.0.1`
   (l'app n'autorise que le HTTPS) :
   ```xml
   <domain-config cleartextTrafficPermitted="true">
       <domain includeSubdomains="false">127.0.0.1</domain>
   </domain-config>
   ```
3. `make install ROBOT_IP=192.168.0.56`

`adb reverse` disparaît si la connexion adb se réinitialise (`adb reverse --list` vide → erreur
`Failed to connect to /127.0.0.1:8000` dans l'app) : le relancer.

**Revenir à la prod** : remettre `LYLO_API_BASE_URL` de prod, annuler la modification de
`network_security_config.xml`, puis `make install`.

---

## 8. Dépannage

| Symptôme | Cause probable |
|---|---|
| « Le robot n'est pas connecté : cette tablette n'a pas les services robot » sur le robot | dépendance Gson absente du build (voir `build.gradle.kts`) ; logs : `NoClassDefFoundError … Gson` |
| Tout est énorme sur le robot | correction de densité absente (`MainActivity.kt`) |
| Une modale est coupée ou zoomée | utiliser `LyloDialog` au lieu de `Dialog` |
| `failed to connect to /192.168.x.x (port 8000)` | backend local joint par le Wi-Fi → passer par `adb reverse` |
| `Failed to connect to /127.0.0.1:8000` | `adb reverse` perdu → `adb reverse tcp:8000 tcp:8000` |
| Tête immobile, pas de liste de lieux, logs `Focus follow start code=-7` | app lancée par `adb` (`am start` / `monkey`) : le launcher du robot ne lui donne pas le contrôle (`-7` = permission refusée). Toujours ouvrir Lylo **depuis l'icône de l'accueil du robot**. Vérif : `adb logcat \| grep "Check permission"` → `current : com.lylo.tablet` |
| Pas de liste de lieux | robot non localisé sur sa carte, ou pas de carte active |
| Pas de message d'accueil | message coupé dans Configuration du robot, ou pas sur la page d'accueil |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | une version signée autrement est installée : la désinstaller d'abord |
