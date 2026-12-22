# Booting real Android on a PC against the GPU backend

Runs stock AOSP Cuttlefish (x86_64, Android 17, from ci.android.com, build
17174557) in an x86_64 UML kernel, with `gpu_core.c` compiled for Linux, and
saves the display frames as pictures. No KVM or phone needed.

- `x86-rig-kernel.patch`, `x86.config`: test-only kernel changes, on top of ../../kernel/patches
- `bootimg.py`, `lpun.py`, `mkandroid.sh`: unpack the image and build plain GPT disks
- `runa.sh <gpu binary> <tag> <seconds>`: boot Android; `fr.sh <tag>`, `st.sh <tag>` inspect it
- `run.sh <old|new> <cube|glmark|info>`: quick test with an ordinary Linux guest

Paths are those of the machine it was written on. The guest needs Mesa's virgl
driver built for Android x86_64 (Cuttlefish itself no longer ships it).
