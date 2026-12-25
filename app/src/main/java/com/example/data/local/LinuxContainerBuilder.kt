package com.example.data.local

import android.content.Context
import android.net.Uri
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Generates an optional, Google Play–compliant Linux Container Bundle (`mcp-studio-linux-container.zip`)
 * containing a real Ubuntu Dockerfile, docker-compose.yml, a dependency-free Python 3 MCP JSON-RPC 2.0
 * server (`linux_container_mcp_server.py`), and a direct start script for Docker, Podman, Crostini,
 * or Android's native Linux Terminal VM—keeping external native Linux binaries cleanly outside the APK.
 */
object LinuxContainerBuilder {

    fun writeContainerZip(outputStream: OutputStream, containerAuthToken: String, studioEndpointHint: String): Long {
        val safeToken = containerAuthToken.ifBlank { "replace_with_container_bearer_token" }
        val safeStudioUrl = studioEndpointHint.ifBlank { "http://127.0.0.1:8788/mcp" }
        val entries = linkedMapOf(
            "Dockerfile" to buildDockerfile(),
            "docker-compose.yml" to buildDockerCompose(safeToken, safeStudioUrl),
            "linux_container_mcp_server.py" to buildPythonMcpServer(),
            "start.sh" to buildStartScript(safeToken, safeStudioUrl),
            "README.md" to buildReadme(safeToken, safeStudioUrl)
        )
        var totalBytes = 0L
        ZipOutputStream(outputStream).use { zos ->
            entries.forEach { (name, body) ->
                val bytes = body.toByteArray(StandardCharsets.UTF_8)
                totalBytes += bytes.size
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return totalBytes
    }

    fun exportToUri(
        context: Context,
        uri: Uri,
        containerAuthToken: String,
        studioEndpointHint: String
    ): Result<Long> = runCatching {
        context.applicationContext.contentResolver.openOutputStream(uri)?.use { out ->
            writeContainerZip(out, containerAuthToken, studioEndpointHint)
        } ?: throw IllegalStateException("Unable to open destination URI for Linux container bundle.")
    }

    private fun buildDockerfile(): String = """
        FROM ubuntu:24.04

        ENV DEBIAN_FRONTEND=noninteractive
        RUN apt-get update && apt-get install -y --no-install-recommends \
            ca-certificates \
            curl \
            git \
            python3 \
            python3-pip \
            nodejs \
            npm \
            ripgrep \
            build-essential \
            && rm -rf /var/lib/apt/lists/*

        RUN useradd -m -u 10001 -s /bin/bash studio \
            && mkdir -p /opt/mcp-linux /workspace \
            && chown -R studio:studio /opt/mcp-linux /workspace

        COPY linux_container_mcp_server.py /opt/mcp-linux/linux_container_mcp_server.py
        COPY start.sh /opt/mcp-linux/start.sh
        RUN chmod +x /opt/mcp-linux/start.sh

        USER studio
        WORKDIR /workspace
        EXPOSE 8787

        CMD ["python3", "/opt/mcp-linux/linux_container_mcp_server.py"]
    """.trimIndent() + "\n"

    private fun buildDockerCompose(token: String, studioUrl: String): String = """
        services:
          mcp-linux:
            build: .
            container_name: mcp-studio-linux
            ports:
              - "127.0.0.1:8787:8787"
            environment:
              - MCP_CONTAINER_HOST=0.0.0.0
              - MCP_CONTAINER_PORT=8787
              - MCP_CONTAINER_TOKEN=${'$'}{MCP_CONTAINER_TOKEN:-$token}
              - STUDIO_MCP_URL=${'$'}{STUDIO_MCP_URL:-$studioUrl}
              - STUDIO_WORKSPACE=/workspace
            volumes:
              - ./workspace:/workspace
            restart: unless-stopped
    """.trimIndent() + "\n"

    private fun buildStartScript(token: String, studioUrl: String): String = """
        #!/usr/bin/env bash
        set -euo pipefail
        export MCP_CONTAINER_HOST="${'$'}{MCP_CONTAINER_HOST:-0.0.0.0}"
        export MCP_CONTAINER_PORT="${'$'}{MCP_CONTAINER_PORT:-8787}"
        export MCP_CONTAINER_TOKEN="${'$'}{MCP_CONTAINER_TOKEN:-$token}"
        export STUDIO_MCP_URL="${'$'}{STUDIO_MCP_URL:-$studioUrl}"
        export STUDIO_WORKSPACE="${'$'}{STUDIO_WORKSPACE:-${'$'}(pwd)/workspace}"
        mkdir -p "${'$'}STUDIO_WORKSPACE"
        echo "Starting MCP Studio Linux Container Server on http://${'$'}MCP_CONTAINER_HOST:${'$'}MCP_CONTAINER_PORT/mcp"
        exec python3 "${'$'}(dirname "${'$'}0")/linux_container_mcp_server.py"
    """.trimIndent() + "\n"

    private fun buildReadme(token: String, studioUrl: String): String = """
        # MCP Studio Optional Linux Container Runtime

        This bundle runs an isolated Linux container exposing an authenticated MCP JSON-RPC 2.0
        server (`linux_exec`, `linux_sysinfo`, `linux_read_file`, `linux_write_file`) that connects
        directly into **MCP Studio** without shipping native ELF binaries inside the Android APK.

        ## Option A: Run with Docker / Podman
        ```bash
        mkdir -p workspace
        docker compose up -d --build
        ```

        ## Option B: Run directly inside Android Linux Terminal VM, Crostini, or Linux Host
        ```bash
        chmod +x start.sh
        ./start.sh
        ```

        ## Connect in MCP Studio
        - **Container Endpoint URL**: `http://127.0.0.1:8787/mcp` (via `adb reverse tcp:8787 tcp:8787` or Android Linux VM loopback) or `http://<YOUR_LINUX_LAN_IP>:8787/mcp`
        - **Bearer Token**: `$token`
        - **Studio Host MCP URL (optional reverse bridge)**: `$studioUrl`
    """.trimIndent() + "\n"

    private fun buildPythonMcpServer(): String = """
        #!/usr/bin/env python3
        import hmac
        import json
        import os
        import platform
        import subprocess
        from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

        HOST = os.environ.get("MCP_CONTAINER_HOST", "0.0.0.0")
        PORT = int(os.environ.get("MCP_CONTAINER_PORT", "8787"))
        TOKEN = os.environ.get("MCP_CONTAINER_TOKEN", "").strip()
        WORKSPACE = os.path.realpath(os.environ.get("STUDIO_WORKSPACE", os.getcwd()))
        os.makedirs(WORKSPACE, exist_ok=True)


        def resolve_safe_path(rel_path: str) -> str:
            cleaned = (rel_path or "").strip().lstrip("/")
            candidate = os.path.realpath(os.path.join(WORKSPACE, cleaned))
            if candidate != WORKSPACE and not candidate.startswith(WORKSPACE + os.sep):
                raise ValueError(f"Path escapes workspace: {rel_path}")
            return candidate


        TOOLS = [
            {
                "name": "linux_exec",
                "description": "Execute a shell command inside the Linux container workspace.",
                "inputSchema": {
                    "type": "object",
                    "required": ["command"],
                    "properties": {
                        "command": {"type": "string"},
                        "timeoutSeconds": {"type": "integer"}
                    }
                }
            },
            {
                "name": "linux_sysinfo",
                "description": "Return Linux OS distribution, kernel, architecture, and workspace path.",
                "inputSchema": {"type": "object", "properties": {}}
            },
            {
                "name": "linux_read_file",
                "description": "Read a UTF-8 file inside the Linux container /workspace.",
                "inputSchema": {
                    "type": "object",
                    "required": ["relativePath"],
                    "properties": {"relativePath": {"type": "string"}}
                }
            },
            {
                "name": "linux_write_file",
                "description": "Write a UTF-8 file inside the Linux container /workspace.",
                "inputSchema": {
                    "type": "object",
                    "required": ["relativePath", "content"],
                    "properties": {
                        "relativePath": {"type": "string"},
                        "content": {"type": "string"}
                    }
                }
            }
        ]


        def call_tool(name: str, args: dict):
            if name == "linux_sysinfo":
                payload = {
                    "system": platform.system(),
                    "release": platform.release(),
                    "machine": platform.machine(),
                    "python": platform.python_version(),
                    "workspace": WORKSPACE,
                }
                return json.dumps(payload, indent=2), False
            if name == "linux_exec":
                cmd = (args.get("command") or "").strip()
                if not cmd:
                    return "command is required", True
                timeout = max(1, min(int(args.get("timeoutSeconds", 60)), 180))
                proc = subprocess.run(
                    ["/bin/bash", "-lc", cmd],
                    cwd=WORKSPACE,
                    capture_output=True,
                    text=True,
                    timeout=timeout,
                )
                out = ""
                if proc.stdout:
                    out += proc.stdout
                if proc.stderr:
                    out += ("\n[stderr]\n" + proc.stderr)
                out = out.strip() + f"\n[exit code {proc.returncode}]"
                return out.strip(), proc.returncode != 0
            if name == "linux_read_file":
                target = resolve_safe_path(args.get("relativePath", ""))
                with open(target, "r", encoding="utf-8") as fh:
                    return fh.read(), False
            if name == "linux_write_file":
                target = resolve_safe_path(args.get("relativePath", ""))
                os.makedirs(os.path.dirname(target), exist_ok=True)
                with open(target, "w", encoding="utf-8") as fh:
                    fh.write(args.get("content", ""))
                return f"Wrote {os.path.relpath(target, WORKSPACE)}", False
            return f"Unknown Linux container tool: {name}", True


        class McpHandler(BaseHTTPRequestHandler):
            def _send(self, code: int, obj: dict):
                raw = json.dumps(obj).encode("utf-8")
                self.send_response(code)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def _authorized(self) -> bool:
                if not TOKEN:
                    return True
                hdr = self.headers.get("Authorization", "")
                presented = hdr[7:].strip() if hdr.lower().startswith("bearer ") else hdr.strip()
                return hmac.compare_digest(TOKEN.encode("utf-8"), presented.encode("utf-8"))

            def do_GET(self):
                if self.path == "/health":
                    self._send(200, {"status": "ok", "runtime": "linux_container"})
                    return
                self._send(404, {"error": "Not found"})

            def do_POST(self):
                if self.path != "/mcp":
                    self._send(404, {"error": "Unknown path"})
                    return
                if not self._authorized():
                    self._send(401, {"error": "Unauthorized"})
                    return
                length = min(int(self.headers.get("Content-Length", "0") or 0), 2 * 1024 * 1024)
                req = json.loads(self.rfile.read(length).decode("utf-8") or "{}")
                rpc_id = req.get("id")
                method = req.get("method", "")
                params = req.get("params") or {}

                if method == "initialize":
                    self._send(200, {
                        "jsonrpc": "2.0",
                        "id": rpc_id,
                        "result": {
                            "protocolVersion": "2024-11-05",
                            "capabilities": {"tools": {"listChanged": False}},
                            "serverInfo": {"name": f"LinuxContainer({platform.machine()})", "version": "1.0.0"}
                        }
                    })
                elif method == "notifications/initialized":
                    self._send(200, {"jsonrpc": "2.0", "id": rpc_id, "result": {}})
                elif method == "tools/list":
                    self._send(200, {"jsonrpc": "2.0", "id": rpc_id, "result": {"tools": TOOLS}})
                elif method == "resources/list":
                    self._send(200, {"jsonrpc": "2.0", "id": rpc_id, "result": {"resources": []}})
                elif method == "prompts/list":
                    self._send(200, {"jsonrpc": "2.0", "id": rpc_id, "result": {"prompts": []}})
                elif method == "tools/call":
                    tool_name = params.get("name", "")
                    args = params.get("arguments") or {}
                    try:
                        text, is_err = call_tool(tool_name, args)
                    except Exception as exc:
                        text, is_err = str(exc), True
                    self._send(200, {
                        "jsonrpc": "2.0",
                        "id": rpc_id,
                        "result": {
                            "content": [{"type": "text", "text": text}],
                            "isError": is_err
                        }
                    })
                else:
                    self._send(200, {
                        "jsonrpc": "2.0",
                        "id": rpc_id,
                        "error": {"code": -32601, "message": f"Method not found: {method}"}
                    })


        if __name__ == "__main__":
            ThreadingHTTPServer((HOST, PORT), McpHandler).serve_forever()
    """.trimIndent() + "\n"
}
