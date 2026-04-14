# AuctorServ

AuctorServ is an Android app that runs a local OpenAI-compatible LLM inference server directly on your device. It lets you download and manage on-device language models, then exposes them over a local HTTP API so that any OpenAI-compatible client (such as Open WebUI, Continue, or your own code) can talk to them — no cloud, no API key, no internet required after the model is downloaded.

## Features

- **OpenAI-compatible REST API** — drop-in replacement for `https://api.openai.com` pointed at your device's local IP
- **Streaming support** — Server-Sent Events (SSE) streaming for chat completions
- **Multiple inference backends** — MediaPipe LLM Inference (`.task` files) and LiteRT-LM (`.litertlm` files, e.g. Gemma 4)
- **Model manager** — browse, download, and switch between models from within the app
- **Runs as a foreground service** — keeps the server alive while the screen is off
- **Fully offline** — all inference runs on-device after the model is downloaded

## API Endpoints

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/v1/models` | List downloaded models |
| `POST` | `/v1/chat/completions` | Chat completions (streaming and non-streaming) |
| `GET` | `/health` | Health probe |

### Example request

```bash
curl http://<device-ip>:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{
    "model": "gemma-4-e2b-it",
    "messages": [{"role": "user", "content": "Hello!"}],
    "stream": false
  }'
```

## Supported Models

Models are sourced from the [litert-community](https://huggingface.co/litert-community) organisation on HuggingFace. The following models are built into the catalogue:

| Model | Format | Size | Notes |
|-------|--------|------|-------|
| Gemma 4 E2B IT | `.litertlm` | ~2.6 GB | Apache 2.0, no token required |
| Gemma 4 E4B IT | `.litertlm` | ~3.65 GB | Apache 2.0, no token required |
| Gemma 3 1B IT | `.task` | — | Apache 2.0, no token required |
| Gemma 3 4B IT | `.task` | — | Requires HuggingFace token |
| Phi-4 Mini | `.task` | — | MIT licence |
| Qwen 3 0.6B | `.task` | — | Apache 2.0 |

For gated models (e.g. some Gemma variants) you will need a [HuggingFace access token](https://huggingface.co/settings/tokens) with the model licence accepted. Enter your token on the Models screen.

## Requirements

- Android 8.0 (API 26) or higher
- Sufficient free storage for the model files (2–8 GB depending on model)
- At least 3 GB RAM recommended for the smallest models

## Building

Open the project in Android Studio and build normally, or from the command line:

```bash
./gradlew assembleDebug
```

## Tech Stack

- **Kotlin** + Jetpack Compose
- **Ktor / CIO** — embedded HTTP server
- **MediaPipe LLM Inference** — `.task` model inference
- **LiteRT-LM** — `.litertlm` model inference (Gemma 4)
- **Kotlin Serialization** — JSON schema for the OpenAI API

## License

See [LICENSE](LICENSE) for details.
