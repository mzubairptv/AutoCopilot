package com.aurocopilot.agent.chat

/**
 * ADR-104 (ACR-C1): the SECOND model port — free text for the grounded chat leg, and nothing else.
 *
 * Spec §12's [com.aurocopilot.agent.slm.LocalModelProvider] returns an Intent and stays the only port
 * the command path uses. This one returns prose, and its only consumer is [GroundedChatLeg], which
 * holds no tool, command or policy handle: whatever text comes back can be shown or discarded, never
 * executed. Every answer it produces is validated ([GroundedAnswerValidator]) before a driver sees it.
 *
 * Implementations are transports (the composition root binds llama-server or the in-process GGUF
 * engine); they throw on any failure, and the leg then falls back to the extractive answer.
 */
fun interface TextGenerationPort {
    /**
     * One completion for [system] + [user], at most [maxTokens] tokens, greedy. Throws when the engine
     * cannot answer (unreachable, timed out, malformed reply).
     */
    fun generate(system: String, user: String, maxTokens: Int): String
}
