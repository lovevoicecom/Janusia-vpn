JANUSIA VPN - APK BANANE KE STEPS (Windows)

1. Android Studio (developer.android.com/studio) aur Git (git-scm.com) install karein.
2. Android Studio > SDK Manager > SDK Tools: NDK 29.0.14206865 aur CMake 3.22 install karein.
3. Command Prompt mein ek-ek line chalayein:
   git clone --recurse-submodules https://github.com/schwabe/ics-openvpn.git
   cd ics-openvpn
   git checkout 660901c
   git submodule update --init --recursive
   git apply ..\janusia_vpn\ics-openvpn.patch      (patch file is ZIP ke andar hai; path apne hisaab se likhein)
4. Is ZIP ke andar ka "main" folder copy karke ics-openvpn ke "main" folder mein paste karein (Replace/merge).
   Aapko PNG icons (res/mipmap-*/ic_yv.png) apne YOUR VPN project se rakhne hain, ya Android Studio mein
   res par right click > New > Image Asset se naya Janusia icon bana lein (purane phone ke liye).
   shahg.png ki ab zaroorat nahi.
5. Android Studio > Open > ics-openvpn folder. Gradle sync ka intezar karein.
6. Build Variants mein "yourvpnOvpn2Debug" chunein > Build > Build APK(s).
   Ya Terminal: gradlew :main:assembleYourvpnOvpn2Debug
7. APK yahan milega: main/build/outputs/apk/yourvpnOvpn2/debug/
8. Play Store ke liye: Build > Generate Signed App Bundle (release). Key file hamesha safe rakhein.

Package ID: in.janusia.vpn  (badalna ho to ics-openvpn.patch mein applicationId badlein, apply karne se pehle)
