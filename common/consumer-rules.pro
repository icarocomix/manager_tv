# Nessuna regola specifica: il protocollo usa org.json senza riflessione.

# libVLC (v1.15.2): classi e metodi chiamati dal codice nativo via JNI.
-keep class org.videolan.libvlc.** { *; }
-dontwarn org.videolan.libvlc.**
