package com.aurocopilot.app.mcp

import com.aurocopilot.app.AuroCopilotGraph
import java.io.PrintStream

/**
 * ADR-129: the standard MCP stdio transport, for local development only: one JSON-RPC message per line on
 * stdin, one response per line on stdout. Lets a stock MCP client (an inspector, an editor) discover and
 * call the catalog against the MOCK vehicle. No network, and nothing in the shell starts it.
 *
 * A write stops at CONFIRMATION_REQUIRED and stays there: there is no driver on this transport to say yes.
 *
 * Run: `java -cp "app/build/install/app/lib/\*" com.aurocopilot.app.mcp.McpStdioMainKt`
 */
fun main() {
    val out = PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, Charsets.UTF_8.name())
    val server = AuroCopilotGraph(modelScript = emptyMap()).localMcpServer()
    System.`in`.bufferedReader(Charsets.UTF_8).forEachLine { line ->
        if (line.isNotBlank()) server.handle(line)?.let { response -> out.println(response) }
    }
}
