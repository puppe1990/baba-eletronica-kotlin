# Babá Eletrônica

[![CI](https://github.com/puppe1990/baba-eletronica-kotlin/actions/workflows/ci.yml/badge.svg)](https://github.com/puppe1990/baba-eletronica-kotlin/actions/workflows/ci.yml)

<img src="docs/icon.png" alt="Ícone da Babá Eletrônica" width="96" align="right" />

Um monitor de bebê caseiro que transforma um **Galaxy S9** parado em câmera, microfone, servidor web e banco SQLite. O **iPhone** abre uma página no Safari, digita o PIN e acompanha o quarto ao vivo — na mesma rede Wi-Fi, sem nuvem e sem conta.

App nativo em **Kotlin** (sem Gradle, sem AndroidX, sem WebView), núcleo testado com **TDD**, persistência em **SQLite** e interface web instalável na Tela de Início do iPhone.

<p>
  <img src="docs/screenshot.png" width="300" alt="Tela principal no iPhone: vídeo ao vivo, medidor de som e linha do tempo" />
  <img src="docs/screenshot-alert.png" width="300" alt="Tela principal com alerta de som ativo" />
</p>
<p>
  <img src="docs/screenshot-settings.png" width="300" alt="Folha de ajustes" />
  <img src="docs/screenshot-event.png" width="300" alt="Detalhe de um evento com snapshot" />
</p>

> Nas capturas, o vídeo é uma ilustração de demonstração (`docs/demo-frame.jpg`). No aparelho, o app mostra a câmera real do S9. As capturas são de uma janela Chromium em viewport de iPhone; o layout foi feito para o Safari mobile (safe areas, toque, MJPEG com fallback por polling e Web Audio).

## O que ele faz

- **Vídeo ao vivo** em MJPEG (~9 fps, 640×480, rotação/mirror automáticos pela orientação física do S9), com fallback automático para polling de JPEG se o navegador não renderizar o stream multipart.
- **Áudio ao vivo** do microfone do S9 para o iPhone via WebSocket + Web Audio API (PCM 16 kHz mono, buffer de jitter de ~160 ms).
- **Lanterna**, **troca de câmera** (traseira/frontal) e **captura de foto** pelo S9.
- **Detecção de som** por RMS/dBFS com sensibilidade ajustável, histerese, tempo mínimo de disparo e de release.
- **Detecção de movimento** por grade de luma 32×24 com sensibilidade ajustável, confirmação em 2 quadros e reset ao trocar câmera/lanterna.
- **Linha do tempo** de eventos com horário, duração, pico e snapshot JPEG; detalhe do evento, exclusão individual e limpeza do histórico.
- **Sino no navegador** (Web Audio) para novos eventos de som e/ou movimento.
- **PIN de 4 a 6 dígitos** gerado no primeiro uso, cookie de sessão `HttpOnly`/`SameSite=Lax` por 30 dias, bloqueio de força bruta (5 tentativas / 30 s) e troca de PIN que derruba os outros aparelhos.
- **Tela nativa no S9** com status, URL, PIN, prévia da câmera, nível de som, bateria, iniciar/pausar, lanterna e troca de câmera.
- **Serviço em primeiro plano** com câmera + microfone, notificação persistente, wake lock e Wi-Fi lock — continua funcionando com a tela apagada.
- **Tudo local**: eventos, ajustes, PIN e snapshots ficam no S9. Nada é enviado para servidores externos.

## Como usar

1. Instale o APK no S9 (veja [Instalação](#instalação-no-s9)).
2. Deixe o S9 na tomada e conectado ao Wi-Fi, com a câmera traseira virada para o quarto.
3. Abra **Babá Eletrônica** no S9 e toque em **Ativar monitoramento**. Permita câmera e microfone.
4. O app mostra um link parecido com `http://192.168.1.100:8080` e um PIN de 4 dígitos.
5. No iPhone, conectado ao mesmo Wi-Fi, abra o link no **Safari** e digite o PIN.
6. Opcional: no Safari, toque em **Compartilhar → Adicionar à Tela de Início** para abrir em tela cheia.
7. Para parar, toque em **Pausar monitoramento** no S9 ou na ação **Parar** da notificação.

O servidor tenta as portas `8080` a `8090` e mostra a que conseguiu abrir.

### Acessar de fora de casa

O app foi feito para a rede local. Se precisar ver o quarto fora de casa, prefira uma VPN privada:

- **Tailscale** (recomendado): instale no S9 e no iPhone, entre na mesma tailnet e abra o IP Tailscale do S9 com a mesma porta.
- **Cloudflare Tunnel**: aponte o túnel para `http://127.0.0.1:8080`; a página detecta HTTPS e usa `wss://` para o áudio.

Não exponha a porta diretamente na internet. O PIN é a única barreira de entrada; use 6 dígitos se for usar fora de casa.

## Arquitetura

```
baba-eletronica-kotlin/
├── core/                     Kotlin JVM puro, sem imports do Android
│   └── src/main/kotlin/br/com/babaeletronica/monitor/
│       ├── MonitorStore.kt       eventos e ajustes em SQLite
│       ├── Detectors.kt          SoundDetector, MotionDetector, níveis
│       ├── Nv21.kt               rotação/espelho de NV21 e grade de luma
│       ├── AudioBuffer.kt        buffer circular de PCM + FrameHub de JPEG
│       ├── EventCoordinator.kt   orquestra detectores, snapshots e banco
│       ├── Http.kt               parser/escritor HTTP/1.1 sem dependências
│       ├── Auth.kt               PIN, sessões, cookies e throttle
│       ├── WebSocket.kt          handshake e frames RFC 6455 (servidor)
│       ├── MonitorApi.kt         rotas JSON, autenticação e páginas
│       ├── MonitorServer.kt      ServerSocket, MJPEG e WebSocket de áudio
│       └── SnapshotStore.kt      snapshots em arquivo + ContentTypes
├── app/                      Android nativo (Kotlin + android.jar)
│   └── src/main/
│       ├── kotlin/com/gestaobem/babaeletronica/
│       │   ├── MainActivity.kt          UI nativa programática
│       │   ├── MonitorService.kt        serviço em primeiro plano
│       │   ├── CameraEngine.kt          android.hardware.Camera + JPEG/NV21
│       │   ├── AudioEngine.kt           AudioRecord 16 kHz
│       │   ├── AndroidSqlDatabase.kt    SQLiteOpenHelper
│       │   ├── AssetWebAssets.kt        assets web → HTTP
│       │   └── AndroidMonitorController.kt
│       ├── assets/web/                  interface web (HTML/CSS/JS/manifest/ícones)
│       └── res/                         tema, ícone adaptativo, ícone da notificação
├── scripts/                  test.sh, build-apk.sh, ensure-tools.sh, generate-icons.py
├── docs/                     capturas e ilustração de demonstração
├── keystore/baba-debug.jks   chave de depuração estável (senha android)
└── .github/workflows/ci.yml  testes + build + artefato APK
```

O `core` não depende de `android.*`: os mesmos testes rodam na JVM e o APK usa o código compilado com `android.jar`. O SQLite é acessado por uma interface mínima (`SqlDatabase`): no Android via `SQLiteDatabase`; nos testes JVM pelo CLI oficial `sqlite3`, exercitando o SQL real.

### Banco SQLite

```sql
CREATE TABLE events (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  type TEXT NOT NULL,              -- 'sound' | 'motion'
  started_at INTEGER NOT NULL,     -- epoch ms
  ended_at INTEGER,
  peak REAL NOT NULL,              -- dBFS (som) ou % de células (movimento)
  snapshot TEXT                    -- nome do JPEG em files/snapshots
);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
```

- Histórico limitado a 300 eventos; os mais antigos e seus snapshots são podados automaticamente.
- Ajustes ficam na tabela `settings`; o PIN também, mas nunca aparece na API nem em logs.
- Snapshots têm nome `tipo_timestamp_id.jpg` e são servidos apenas com sessão válida.

### API HTTP

| Método | Rota | Descrição |
| --- | --- | --- |
| `GET` | `/` e assets | Página, CSS, JS, manifest e ícones |
| `GET` | `/healthz` | `{ok, app, version}` sem autenticação |
| `POST` | `/api/login` | `{pin}` → cria cookie de sessão |
| `POST` | `/api/logout` | Encerra a sessão atual |
| `GET` | `/api/status` | Runtime, sensores, bateria, ajustes e eventos ativos |
| `POST` | `/api/settings` | Atualiza ajustes parcialmente (validados) |
| `POST` | `/api/torch` | `{on: boolean}` |
| `POST` | `/api/camera` | `{facing: "back" \| "front"}` |
| `POST` | `/api/pin` | Troca o PIN e revoga as outras sessões |
| `GET` | `/api/events?limit=&before=` | Lista paginada de eventos |
| `DELETE` | `/api/events/{id}` | Apaga um evento e seu snapshot |
| `POST` | `/api/events/clear` | Apaga todo o histórico |
| `GET` | `/api/events/{id}/snapshot.jpg` | Snapshot do evento |
| `GET` | `/api/frame.jpg` | Último quadro JPEG (ou 503) |
| `GET` | `/stream.mjpg` | Stream multipart `babaFrame` |
| `GET` | `/ws/audio` (upgrade) | WebSocket binário com PCM 16 kHz |

Todas as respostas levam `X-Content-Type-Options`, `X-Frame-Options: DENY`, `Referrer-Policy`, `Permissions-Policy` e CSP restritiva. O WebSocket e o MJPEG exigem o mesmo cookie de sessão; o login é limitado por IP.

## TDD e testes

```sh
bash scripts/test.sh
```

O comando baixa JUnit 4, Hamcrest e org.json para `.tools/` e roda **105 testes** em 12 classes:

| Classe | Cobertura |
| --- | --- |
| `MonitorStoreTest` | Schema, defaults, validação, PIN, eventos, paginação, poda, limpeza, escape de SQL e compatibilidade com o SQLite 3.22 do Android 10 (sem `UPSERT`) |
| `SoundDetectorTest` | RMS/dBFS, mapeamento de sensibilidade, disparo por tempo, histerese, release, reset, novo limiar |
| `MotionDetectorTest` | Sensibilidade, confirmação em 2 quadros, histerese de release, reset, grade vazia |
| `Nv21Test` | Rotação 0/90/180/270°, espelho, pares VU, dimensões, erros, grade de luma |
| `AudioBufferTest` / `FrameHubTest` | Buffer circular, cursores, espera bloqueante, timeout, close |
| `HttpTest` | Parser, query codificada, cookies, limites, respostas JSON, serialização binária |
| `AuthTest` | Sessões, expiração, revogação, cookie, throttle, comparação de PIN |
| `WebSocketTest` | Accept key da RFC 6455, frames de 7/16/64 bits, ping/close |
| `SnapshotStoreTest` | Nomes, leitura, exclusão, path traversal, ContentTypes, assets |
| `EventCoordinatorTest` | Ciclo completo som/movimento, desligar detecção, reset, poda com snapshots, close, falha de snapshot |
| `MonitorServerTest` | Servidor real em porta efêmera: login, bloqueio, status, ajustes, lanterna/câmera, eventos, snapshots, PIN, MJPEG, WebSocket, 404/405 |

O `MonitorServerTest` sobe o `MonitorServer` de verdade e faz chamadas HTTP, MJPEG e WebSocket por sockets reais, com um banco SQLite em arquivo temporário. O `test.sh` também valida a sintaxe de `app.js` com `node --check` quando o Node está disponível.

### Build do APK

```sh
bash scripts/build-apk.sh
# APK: build/baba-eletronica.apk
```

O build usa `kotlinc` + `aapt2` + `d8` + `apksigner`, sem Gradle:

- `minSdk 26`, `targetSdk 29` (testado no Galaxy S9+ com Android 10).
- Sem AndroidX, Google Play Services, WebView ou bibliotecas de terceiros no APK.
- `android-34.jar` é baixado para `.tools/` (ou copiado do `ANDROID_HOME` no CI).
- Assinado com `keystore/baba-debug.jks` (alias `debug`, senha `android`) para que builds locais e do CI possam atualizar o mesmo APK. **É uma chave de depuração pública** — não use na Play Store.

Dependências no Termux: `pkg install kotlin openjdk-17 aapt2 apksigner d8 sqlite nodejs` (Node opcional). No Ubuntu/CI: JDK 17, Kotlin 2.5.0, `sqlite3`, Android SDK platforms 34 e build-tools 35.0.0.

## Instalação no S9

Baixe `baba-eletronica.apk` na aba [Releases](../../releases) ou compile com `bash scripts/build-apk.sh` e instale no S9 (habilitando "Instalar apps desconhecidos" para o gerenciador de arquivos/navegador). O APK também é publicado como artefato em cada execução do GitHub Actions.

Se o Google Play Protect abrir uma verificação na primeira instalação, mantenha a tela do instalador aberta até terminar (uns 15 segundos).

Ao abrir pela primeira vez, toque em **Ativar monitoramento** e permita câmera e microfone. O PIN inicial aparece na tela nativa e não é registrado em lugar nenhum além do SQLite do aparelho.

## Limitações e notas honestas

- A detecção de som mede **nível (dBFS)** e duração; ela não classifica choro versus outros barulhos. A linha do tempo chama o evento de "Som alto" de propósito.
- Vídeo é MJPEG (JPEG a ~9 fps em 640×480), não H.264/WebRTC. É suficiente para acompanhar o quarto e funciona em qualquer navegador, mas consome mais dados na rede local que um stream moderno.
- Sem gravação contínua de vídeo/áudio: só há snapshots JPEG de eventos e histórico em SQLite.
- O servidor é HTTP na rede local. Para fora de casa, use VPN/túnel conforme acima.
- O iPhone não envia áudio para o S9 (não há talkback); o áudio é apenas do quarto para o navegador.
- Testado no Galaxy S9+ (SM-G9650, Android 10) em 30/12/2026: instalação, serviço em primeiro plano, câmera traseira/frontal, lanterna, MJPEG, detecção de movimento com snapshot, áudio por WebSocket, controles remotos e reinício automático do serviço. Outros Androids com API 26+ devem funcionar, mas câmera/rotação podem variar por fabricante.

## Licença

MIT — veja [LICENSE](LICENSE). A chave em `keystore/` é apenas de depuração.
