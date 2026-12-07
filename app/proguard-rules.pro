# TunnelBridge — regras de blindagem (R8/ProGuard) da versão de loja (release).
# Objetivo: ofuscar nomes de classes/métodos/campos, remover o que não é usado,
# tirar logs e tornar a descompilação bem mais difícil de entender.
# (Nenhuma proteção torna um APK Android impossível de abrir: isto eleva o
# custo de quem tenta, não o elimina. Ver limites explicados ao usuário.)

# Ofuscação agressiva: embaralha pacotes e junta classes que puder.
-repackageclasses
-allowaccessmodification
-overloadaggressively
-mergeinterfacesaggressively

# Dificulta a leitura de uma descompilação (Jadx/apktool): nomes curtos sem padrão óbvio.
-obfuscationdictionary proguard-dict.txt
-classobfuscationdictionary proguard-dict.txt
-packageobfuscationdictionary proguard-dict.txt

# Remove toda a informação de depuração do bytecode final.
-renamesourcefileattribute ""
-keepattributes !SourceFile,!LineNumberTable,!LocalVariableTable,!LocalVariableTypeTable

# Tira logs do Logcat na versão de loja (não custa nada e evita vazar detalhes internos).
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
    public static *** i(...);
    public static *** w(...);
    public static *** e(...);
}

# ---- O que não pode ser ofuscado (quebraria o app) ----

# JNI: o .so nativo (hev-socks5-tunnel) chama estes métodos pelo nome exato.
-keep class hev.htproxy.TProxyService { *; }

# Leitura do QR pela câmera (zxing-android-embedded) e geração do QR.
-keep class com.journeyapps.barcodescanner.** { *; }
-keep class com.google.zxing.** { *; }

# org.json: usamos campos e tipos via reflexão da biblioteca padrão do Android.
-dontwarn org.json.**

# Compose e AndroidX: regras próprias já cuidam disto; mantemos para segurança.
-keep class androidx.compose.runtime.** { *; }
-dontwarn androidx.compose.**

# FileProvider e metadados do manifesto.
-keep class androidx.core.content.FileProvider { *; }

# Não ofusca o nome dos enums usados por valueOf()/name() implícitos do Kotlin.
-keepclassmembers enum * { *; }

-dontwarn kotlinx.coroutines.**

# ---- Google AdMob / Play Services Ads (avisos de classes novas do Android e reflexão)
-keep class com.google.android.gms.ads.** { *; }
-dontwarn com.google.android.gms.**
-dontwarn android.media.LoudnessCodecController
-dontwarn android.media.LoudnessCodecController$OnLoudnessCodecUpdateListener

# Nossas classes de dados/JSON usadas via reflexão da org.json ou por nome pela atualização.
-keep class com.tunnelnet.RestartReceiver { *; }

# Remove println() além dos Log.* no release.
-assumenosideeffects class java.io.PrintStream {
    public void println(...);
    public void print(...);
}
