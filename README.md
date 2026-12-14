# Server Haven

Build, run and manage Minecraft servers from one window. Pick a server type and version, and Server Haven downloads and sets
it up, starts it, shows its console, and lets you add mods, plugins and data packs, import modpacks, move a server to a newer
Minecraft version and keep an eye on crashes.

Server Haven brings its own Java, so there is nothing else to install first.

## Install

### Windows

1. Download the installer (the `.msi` file) from **[serverhaven.com](https://serverhaven.com)**.
2. Double-click it and follow the steps. You can choose the folder and whether to add shortcuts.
3. Windows asks for permission to install. Allow it.
4. Open **Server Haven** from the Start menu or the desktop shortcut.

The installer isn't code-signed yet, so Windows may say the publisher is unknown or show a "Windows protected your PC" notice.
Choose **More info**, then **Run anyway**, if you downloaded it from serverhaven.com.

To remove it, use **Settings > Apps > Installed apps**. To update, press **Check for updates** in the sidebar: Server Haven
downloads the newest installer and installs it over the old version (it also looks by itself once a day when it starts).

### Linux

Download the package for your system from the
[releases page](https://github.com/YaBoiChips/ServerHaven/releases), then install it. These are for 64-bit PCs
(x86_64 / amd64) with a desktop (X11 or Wayland), because Server Haven is a window program.

**Debian, Ubuntu, Linux Mint** (the `.deb` file):

```sh
sudo apt install ./serverhaven_*.deb
```

**Fedora** (the `.rpm` file):

```sh
sudo dnf install ./serverhaven-*.rpm
```

**Any other distribution**, such as Arch or openSUSE (the `.tar.gz` file, no root needed): unpack it anywhere and run the program inside.

```sh
tar -xzf ServerHaven-*-linux-*.tar.gz
./ServerHaven/bin/ServerHaven
```

The `.deb` and `.rpm` add **ServerHaven** to your applications menu and put the program in `/opt/serverhaven`, so you can also
start it from a terminal with `/opt/serverhaven/bin/ServerHaven`.

To remove it: `sudo apt remove serverhaven` or `sudo dnf remove serverhaven` (for the `.tar.gz`, delete the folder).

To update, install the newer package the same way; it replaces the old version. Server Haven can't update itself on Linux:
when it finds a newer version, its update window opens the releases page for you.

## Your servers

Your servers, worlds and settings are kept in a `ServerHaven` folder in your home folder by default (`C:\Users\<you>\ServerHaven`
on Windows, `~/ServerHaven` on Linux). Installing, updating and uninstalling Server Haven leave that folder alone.

Drag a server up or down in the list to put your servers in the order you like.

Minecraft servers need you to accept Mojang's EULA. Server Haven shows it and asks before it starts a server for the first time.

### Mods, plugins and data packs

Each server has a **Mods** or **Plugins** tab and a **Data packs** tab. **Find** searches Modrinth (mods and data packs),
Hangar (plugins) and CurseForge (data packs and modpacks) and installs what you pick, with the libraries it needs.

### Starting a new server with mods

Choose **Forge**, **Fabric** or **NeoForge** on the new server page and a **Mods** row appears. It is optional, and takes
any mix of:

- **Add modpack...**: a Modrinth `.mrpack` or CurseForge `.zip` file you downloaded. The page switches to the server type,
  Minecraft version and loader version the pack was made for.
- **Find mods...**: mods from Modrinth. What they need is added for you.
- **Add files...**: mod `.jar` files already on your PC.

Everything is installed before the server's first start, so the world is made with the mods. If something can't be installed
(for example a mod whose author only allows downloading it from its own page), Server Haven lists it and asks before
starting: wait and add it yourself, or start without it.

### Updating a server to a newer Minecraft version

Stop the server and press **Update...**. Choose the version to move to (and the build, for server types that have them), then
**Check what can be updated**. Server Haven looks up every mod, plugin and data pack on Modrinth, Hangar and CurseForge and
shows you:

- **Can be updated**: a version that works on the new Minecraft exists. Untick the ones you want to leave alone.
- **Can't be updated**: no version exists for it (or it can't be downloaded automatically). Tick the ones to turn off, so the
  server can still start; they stay in their folder with `.disabled` on the name.
- **Already work**: they list the new version as supported and stay as they are.

Nothing changes until you press **Update the server**. Then Server Haven saves a copy of the world (a newer Minecraft changes
the world, and an older one can't open it again), installs the new server software, and updates and turns off what you chose.
The old `server.jar` goes to `old-server`, and replaced files go to `old-mods`, `old-plugins` or `old-datapacks`, so nothing is
deleted. Choosing the version the server is already on updates only the newest build and the add-ons that have newer files.

## Building the installers yourself

- Windows: `installer\build-installer.ps1` (needs JDK 26 and the WiX Toolset).
- Linux: `installer/build-linux.sh` (needs JDK 26, and on Linux only).

[installer/RELEASING.md](installer/RELEASING.md) explains how a new version is published and how installed copies pick it up.
