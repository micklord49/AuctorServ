package com.auctorserv.data

/**
 * Catalogue of models known to work with the MediaPipe LLM Inference API (LiteRT).
 *
 * Models use the .task bundle format and are hosted on HuggingFace in the
 * litert-community organisation. Files are served directly (no zip wrapper).
 *
 * Most models here are Apache 2.0 and can be downloaded without a token.
 * If you add gated models (e.g. older Gemma 2/3), you will need a HuggingFace
 * access token (huggingface.co/settings/tokens) with the model license accepted.
 *
 * Authentication: HTTP Bearer token — Authorization: Bearer hf_...
 * Enter your token in the Models screen if downloading gated models.
 */
object ModelRepository {

    private const val HF_BASE = "https://huggingface.co"

    val models: List<ModelInfo> = listOf(

        // ── Gemma 4 (Apache 2.0 — no HuggingFace token required) ─────────────
        // These use the .litertlm format loaded via the LiteRT-LM SDK.
        // The -web.task files in the same repo are WebGPU/browser-only and
        // are NOT compatible with the Android LlmInference / LiteRT-LM APIs.

        ModelInfo(
            id = "gemma-4-e2b-it",
            name = "Gemma 4 E2B IT",
            description = "Google Gemma 4 ~2B effective parameter instruction-tuned model. " +
                    "~2.58 GB. Apache 2.0 licence — no token or license agreement required.",
            downloadUrl = "$HF_BASE/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            fileSizeBytes = 2_580_000_000L,
            fileName = "gemma-4-E2B-it.litertlm",
            backend = InferenceBackend.CPU,
            minRamMb = 3072,
            infoUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm"
        ),

        ModelInfo(
            id = "gemma-4-e4b-it",
            name = "Gemma 4 E4B IT",
            description = "Google Gemma 4 ~4B effective parameter instruction-tuned model. " +
                    "~3.65 GB. Better quality than E2B. Apache 2.0 licence — no token required.",
            downloadUrl = "$HF_BASE/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            fileSizeBytes = 3_650_000_000L,
            fileName = "gemma-4-E4B-it.litertlm",
            backend = InferenceBackend.CPU,
            minRamMb = 4096,
            infoUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm"
        ),

        // ── Open-licence models (no HuggingFace token required) ──────────────

        ModelInfo(
            id = "qwen2.5-1.5b-instruct-q8",
            name = "Qwen 2.5 1.5B Instruct — Q8",
            description = "Alibaba Qwen 2.5 1.5B instruction-tuned, Q8 quantised. ~1.57 GB. " +
                    "Apache 2.0 licence — no token or license agreement required.",
            downloadUrl = "$HF_BASE/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_seq128_q8_ekv1280.task",
            fileSizeBytes = 1_570_000_000L,
            fileName = "Qwen2.5-1.5B-Instruct_seq128_q8_ekv1280.task",
            backend = InferenceBackend.CPU,
            minRamMb = 2048,
            infoUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct"
        ),

        ModelInfo(
            id = "tinyllama-1.1b-chat-q8",
            name = "TinyLlama 1.1B Chat — Q8",
            description = "TinyLlama 1.1B chat model, Q8 quantised. ~1.15 GB. " +
                    "Apache 2.0 licence — no token or license agreement required.",
            downloadUrl = "$HF_BASE/litert-community/TinyLlama-1.1B-Chat-v1.0/resolve/main/TinyLlama-1.1B-Chat-v1.0_multi-prefill-seq_q8_ekv1280.task",
            fileSizeBytes = 1_150_000_000L,
            fileName = "TinyLlama-1.1B-Chat-v1.0_multi-prefill-seq_q8_ekv1280.task",
            backend = InferenceBackend.CPU,
            minRamMb = 2048,
            infoUrl = "https://huggingface.co/litert-community/TinyLlama-1.1B-Chat-v1.0"
        )
    )

    fun findById(id: String): ModelInfo? = models.find { it.id == id }
}
