# TunnelBridge

App Android único com dois modos:

- **Aparelho A (Gateway):** serviço em primeiro plano com servidor SOCKS5 (TCP + UDP) e canal de controle HTTP/JSON; detecta o IP do Hotspot e mostra um QR Code com IP, portas e token da sessão.
- **Aparelho B (Cliente):** lê o QR, pede a permissão de VPN e envia **só** WhatsApp, WhatsApp Business, Instagram e o mini navegador do app pelo túnel (`addAllowedApplication` + `hev-socks5-tunnel`). O resto do celular fica fora.

## Estrutura
```
app/src/main/java/com/tunnelbridge/
  MainActivity.kt          interface (Compose): início, Aparelho A, Aparelho B, mini navegador
  AppState.kt              estado/logs compartilhados
  Session.kt               conteúdo do QR Code
  NetUtils.kt              detecção de IP do hotspot, gateway Wi-Fi, rotas
  QrUtils.kt / Notif.kt    QR Code e notificações
  host/HostService.kt      ForegroundService do Aparelho A (WakeLock)
  host/Socks5Server.kt     SOCKS5 com usuário/senha, CONNECT e UDP ASSOCIATE
  host/ControlServer.kt    canal de troca: /hello, /ping, /send
  client/ClientVpnService.kt  VpnService por app + tun2socks + heartbeat/reconexão
  client/ControlClient.kt  cliente do canal de controle
app/src/main/java/hev/htproxy/TProxyService.java  ponte JNI do hev-socks5-tunnel
scripts/build-native.sh    compila o hev-socks5-tunnel com o NDK
.github/workflows/build.yml  compila o APK automaticamente no GitHub Actions
```

## Compilar
**GitHub Actions:** envie o projeto para um repositório; a aba *Actions* gera `TunnelBridge-apk` (debug e release, ambos assinados).

**Local (Android Studio + NDK):**
```
./scripts/build-native.sh      # gera app/src/main/jniLibs/*/libhev-socks5-tunnel.so
gradle :app:assembleDebug      # ou abra a pasta no Android Studio e use Build > Build APK
```

## Uso
1. Instale o APK nos dois celulares (permitir "fontes desconhecidas").
2. **Aparelho A:** ligue a internet e o Hotspot → abra o app → *Usar como Aparelho A* → *Iniciar gateway*. O QR Code aparece.
3. **Aparelho B:** conecte no Wi‑Fi do Hotspot do A (de preferência com dados móveis desligados) → abra o app → *Usar como Aparelho B* → *Ler QR Code* → aceite a permissão de VPN.
4. Pronto: WhatsApp, Instagram e o mini navegador do B passam pelo A. No mini navegador, *Enviar ao A* manda o link; o A abre o link pela conexão dele e devolve status e título.
5. Nos dois aparelhos, toque em *Liberar otimização de bateria* para funcionar com a tela bloqueada.

O app lembra o modo escolhido e a última sessão (botão *Reconectar*). Se o A for reiniciado, o token muda — leia o QR de novo.
