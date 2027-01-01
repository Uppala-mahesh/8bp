# Reproduce app-v2.7.0-free.apk from root app-debug-v2.6.8-free.apk.
# Run from the repo root. Requires: JDK 21 on PATH, .build/apktool_2.12.1.jar,
# .build/bt/android-14/{zipalign.exe,apksigner.bat}, keystore/free-release.jks,
# py (Python launcher).
$ErrorActionPreference = 'Stop'

# 1. Decode (resources raw/untouched via -r)
java -jar .build/apktool_2.12.1.jar d -r -f -o work/decoded app-debug-v2.6.8-free.apk

# 2. Apply smali patches to work/decoded/smali_classes2:
#    - com/mecasoft/aimingmaster/SeSticNotionesExteating.smali, method bm(ZZ)V:
#      replace `throw p1` at :cond_f with `return-void`
#      (after the "should NOT switch the state in method: [onCheckedChanged]!"
#      RuntimeException allocation)
#    - com/mecasoft/aimingmaster/ay.smali, method v(...;Z)V: insert aq:Z guard
#      after :cond_1 (see docs/v2.7.0-free-build.md for the exact snippet)
#    - com/mecasoft/aimingmaster/ay.smali, method i(...): force-bypass gates
#      cl.h -> const/4 v2, 0x1 and cl.cn -> const/4 v0, 0x1

# 3. Assemble
java -jar .build/apktool_2.12.1.jar b work/decoded -o work/apktool_rebuilt.apk

# 4. Swap only classes2.dex into a copy of the original APK
py work/scripts/swap_classes2.py

# 5. Zipalign (page-aligned for uncompressed .so entries)
.build/bt/android-14/zipalign.exe -p -f 4 work/unsigned.apk work/aligned.apk

# 6. Sign with the free-release keystore
cmd /c ".build/bt/android-14/apksigner.bat sign --ks keystore/free-release.jks --ks-key-alias free --ks-pass pass:freeforever --key-pass pass:freeforever --out out/app-v2.7.0-free.apk work/aligned.apk"

# 7. Verify signature + cert SHA-256
cmd /c ".build/bt/android-14/apksigner.bat verify --print-certs --verbose out/app-v2.7.0-free.apk"
# Expected cert SHA-256:
# 29f370361955d22fc555169e8587602d208ea8cf08d323b0c86bba9473c48421