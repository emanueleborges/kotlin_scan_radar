# BleRadar

Aplicativo Android da **Prática 1 — BLE Radar (Scan + Proximidade + Radar)** do curso de IoT / Android Embarcado (Unicamp).

O app roda no **Android do Raspberry Pi 5** (ou em qualquer device com BLE), realiza **varredura BLE**, mantém uma lista atualizada de dispositivos, exibe **RSSI bruto** e **RSSI suavizado** (média móvel EMA), classifica a **proximidade** e desenha um **radar** (pontos mais perto do centro = sinal mais forte).

| Item | Valor |
|------|--------|
| Package / applicationId | `com.example.bleradar` |
| Linguagem | Kotlin |
| Min SDK | 26 |
| Target / Compile SDK | 35 |
| UI | Views + ViewBinding + RecyclerView + `RadarView` custom |
| Hardware alvo | Raspberry Pi 5 (AOSP) com Bluetooth ligado |

---

## Objetivos

1. Usar a pilha BLE nativa do Android para **scan** (não conexão GATT).
2. Atualizar um mapa de devices indexado pelo endereço MAC.
3. Calcular RSSI suavizado (EMA) e proximidade heurística.
4. Visualizar o resultado em lista + radar.
5. Responder às questões da Parte C (média móvel e calibração).

> **Importante:** RSSI **não** é distância em metros. Radar e classes de proximidade são heurísticas para comparação relativa em sala.

---

## Arquitetura

### Fluxo BLE (API Android)

```
BluetoothManager
    → BluetoothAdapter
        → BluetoothLeScanner
            → startScan(ScanSettings)
                → ScanCallback.onScanResult(ScanResult)
                    → BluetoothDevice (address, name?)
                    → RSSI (dBm)
```

| Componente | Papel no app |
|------------|----------------|
| `BluetoothManager` | Entrada via `getSystemService(BLUETOOTH_SERVICE)` |
| `BluetoothAdapter` | Verifica se o BT está ligado (`isEnabled`) e obtém o scanner |
| `BluetoothLeScanner` | `startScan` / `stopScan` — motor do scan |
| `ScanSettings` | `SCAN_MODE_LOW_LATENCY` (alta responsividade; mais consumo) |
| `ScanCallback` | Entrega assíncrona dos anúncios BLE |
| `ScanResult` | Encapsula device + RSSI do momento |
| `BluetoothDevice` | `address` (chave estável) e `name` (pode ser null) |

### Fluxo interno do app

```mermaid
flowchart LR
  A[MainActivity] -->|startScan| B[BluetoothLeScanner]
  B -->|onScanResult| C[Mapa devices por MAC]
  C --> D[SignalUtils.smoothRssi]
  D --> E[SignalUtils.proximityFromRssi]
  E --> F[DeviceInfo]
  F --> G[DeviceAdapter / RecyclerView]
  F --> H[RadarView]
```

1. `MainActivity` solicita permissões e inicia o scan.
2. Cada anúncio atualiza `LinkedHashMap<String, DeviceInfo>`.
3. `SignalUtils` aplica EMA + classificação de proximidade.
4. A UI é atualizada de forma **throttleada** (~250 ms) para evitar crash no `RecyclerView` sob flood de eventos.
5. `RadarView` mapeia RSSI suavizado → raio (sinal forte = centro).

### Camadas

| Camada | Pacote / arquivo | Responsabilidade |
|--------|------------------|------------------|
| Apresentação | `MainActivity`, `ui/*`, `res/layout/*` | Permissões, scan, lista, radar |
| Domínio | `model/DeviceInfo.kt` | Estado de um device detectado |
| Utilitário de sinal | `util/SignalUtils.kt` | EMA, proximidade, mapeamento para o radar |

---

## Estrutura do projeto

O projeto Android está na **raiz** do repositório (`unicamp-projeto/`):

```
unicamp-projeto/                 ← abrir esta pasta no Android Studio
├── README.md
├── .gitignore
├── build.gradle.kts
├── settings.gradle.kts          # rootProject.name = "BleRadar"
├── gradle.properties
├── gradlew / gradlew.bat
├── gradle/wrapper/
├── evidence/                    # prints do experimento (Q1/Q2)
├── evidence_scan.png
├── Emanuel_Borges_Pratica1_BLE_Radar_Respostas.pdf
└── app/
    ├── build.gradle.kts         # ViewBinding, minSdk 26, deps AndroidX
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml  # BLE feature + permissões
        ├── java/com/example/bleradar/
        │   ├── MainActivity.kt
        │   ├── model/
        │   │   └── DeviceInfo.kt
        │   ├── util/
        │   │   └── SignalUtils.kt
        │   └── ui/
        │       ├── DeviceAdapter.kt
        │       └── RadarView.kt
        └── res/
            ├── layout/
            │   ├── activity_main.xml
            │   └── item_device.xml
            ├── values/
            │   ├── strings.xml
            │   ├── colors.xml
            │   └── themes.xml
            └── drawable/
                └── ic_launcher.xml
```

---

## Processamento de sinal

Arquivo: `app/src/main/java/com/example/bleradar/util/SignalUtils.kt`

### Média móvel exponencial (EMA) — Questão 2

```text
smoothed = α · raw + (1 − α) · previous
```

- `EMA_ALPHA = 0.35` (padrão)
- `USE_EMA = true` na entrega final  
  - `false` → `smoothRssi` devolve o RSSI bruto (experimento da Q2)

### Proximidade — Questão 3 (calibrada no Raspberry)

| Classe | Limiar (RSSI suavizado) | Label UI |
|--------|-------------------------|----------|
| `VERY_NEAR` | ≥ −45 dBm | Muito perto |
| `NEAR` | ≥ −60 dBm | Perto |
| `MID` | ≥ −75 dBm | Médio |
| `FAR` | &lt; −75 dBm | Longe |

Função: `proximityFromRssi(rssiSmoothed)`.

### Radar

`rssiToRadarFraction` normaliza o RSSI suavizado para um raio relativo `[0.05, 0.95]`. O ângulo de cada device é estável (hash do MAC) para o ponto não “pular” a cada update.

---

## Permissões e Manifest

Em `AndroidManifest.xml`:

- `uses-feature` `android.hardware.bluetooth_le` (`required=true` — didático)
- Android 12+ (API 31+):
  - `BLUETOOTH_SCAN` com `usesPermissionFlags="neverForLocation"`
  - `BLUETOOTH_CONNECT`
- APIs &lt; 31: `BLUETOOTH`, `BLUETOOTH_ADMIN`, `ACCESS_FINE_LOCATION` (`maxSdkVersion=30`)

O app solicita as permissões em **runtime** antes de iniciar o scan.

---

## Requisitos

- Android Studio (Ladybug / recente) ou JDK 17 + Android SDK
- Device com BLE:
  - **Raspberry Pi 5** com AOSP (cenário da prática), ou
  - celular/tablet Android com Bluetooth Low Energy
- `adb` no PATH (platform-tools)

---

## Como abrir e compilar

### Android Studio (recomendado)

1. **File → Open** → selecione a **raiz deste repositório** (`unicamp-projeto`)
2. Aguarde o **Sync Gradle**
3. Conecte o Raspberry (`adb devices` deve listar o device)
4. Selecione o target e clique em ▶ **Run**

### Linha de comando

```bash
cd /caminho/para/unicamp-projeto
./gradlew :app:assembleDebug

# Instalar no device conectado (troque o serial se houver emulador também)
adb devices
adb -s <SERIAL> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <SERIAL> shell am start -n com.example.bleradar/.MainActivity
```

---

## Conectar o Raspberry via ADB (wireless)

No Raspberry: **Opções do desenvolvedor → Depuração sem fio**.

1. Em **Parear dispositivo com código de pareamento**, anote **IP:porta** e o **código de 6 dígitos**.
2. No Mac:

```bash
adb pair <IP>:<PORTA_DE_PAREAMENTO>
# digite o código quando solicitado

adb connect <IP>:<PORTA_DE_CONEXAO>
adb devices
```

A porta de **pareamento** é diferente da porta de **conexão**. Ambas aparecem na UI do Android.

---

## Como usar o app

1. Ligue o **Bluetooth** no Raspberry.
2. Abra o **BleRadar** (o scan inicia automaticamente após as permissões).
3. Ou use **Iniciar scan** / **Parar scan**.
4. Aproxime/afaste um celular (ou observe TVs/beacons próximos).
5. Observe:
   - lista: nome, MAC, RSSI bruto, Suav., proximidade
   - radar: pontos mais centrais = sinal mais forte

### Desinstalar

```bash
adb uninstall com.example.bleradar
```

---

## Parte C — o que entregar / onde mexer

| Questão | O que fazer | Onde |
|---------|-------------|------|
| **1** | Analisar devices, RSSI, obstáculos e realismo da classificação | Experimento + relatório |
| **2** | Localizar média móvel; testar sem suavização | `SignalUtils.ema` / `smoothRssi` / `USE_EMA` |
| **3** | Calibrar `VERY_NEAR` / `NEAR` / `MID` / `FAR` | `SignalUtils.proximityFromRssi` |

Relatório com prints e respostas:

- `Emanuel_Borges_Pratica1_BLE_Radar_Respostas.pdf`
- Evidências em `evidence/` e `evidence_scan.png`

Pacote sugerido de entrega: zip da raiz do projeto (código + PDF).

---

## Experimentos úteis (Q2)

```kotlin
// Em SignalUtils.kt — teste sem média móvel
const val USE_EMA: Boolean = false

// Entrega final
const val USE_EMA: Boolean = true
```

Com `USE_EMA = false`, a coluna **Suav.** fica igual ao RSSI bruto e a UI oscila mais.

---

## Troubleshooting

| Sintoma | Possível causa | O que fazer |
|---------|----------------|-------------|
| `adb devices` vazio | Sem pareamento / Wi‑Fi diferente | Refazer `adb pair` / `adb connect` |
| App pede permissão e não scaneia | Permissão negada | Conceder Bluetooth (e Location em APIs antigas) |
| Toast “Bluetooth desligado” | BT off | Ligar Bluetooth nas configurações |
| Lista vazia | Poucos advertisers BLE | Aproximar celular com BT ligado / aguardar |
| Botão fora da tela | Layout antigo | Use a versão atual (layout landscape split) |
| “BleRadar keeps stopping” | Update agressivo no RecyclerView | Versão atual já faz throttle + `post` na UI |
| Emulador sem devices | Emulador em geral **não** tem BLE real | Use o Raspberry ou um celular físico |

---

## Evidências incluídas

| Arquivo | Descrição |
|---------|-----------|
| `evidence_scan.png` | Execução no Raspberry |
| `evidence/q1_dispositivos.png` | Q1 — scan com EMA (lista + radar) |
| `evidence/q2_sem_ema.png` | Q2 — `USE_EMA=false` (RSSI == Suav.) |

---

## Licença / uso acadêmico

Material produzido para a **Prática 1** da disciplina. Uso acadêmico conforme orientações do curso e do Google Classroom.

---

## Referência rápida de APIs

Documentação oficial Android:

- [Bluetooth low energy overview](https://developer.android.com/guide/topics/connectivity/bluetooth/ble-overview)
- [Bluetooth permissions](https://developer.android.com/guide/topics/connectivity/bluetooth/permissions)
- [`BluetoothLeScanner`](https://developer.android.com/reference/android/bluetooth/le/BluetoothLeScanner)
- [`ScanSettings`](https://developer.android.com/reference/android/bluetooth/le/ScanSettings)
