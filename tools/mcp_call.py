"""Call AIBuild's MCP tools from the command line, for testing and scripting.

    python tools/mcp_call.py list
    python tools/mcp_call.py get_status
    python tools/mcp_call.py look_around '{"radius": 8}'
    python tools/mcp_call.py build '{"name":"pillar","blocks":[{"block":"stone","x":0,"y":64,"z":0,"y2":70}]}'

The port defaults to 25586; set AIBUILD_MCP_URL to point elsewhere and
AIBUILD_MCP_TOKEN if mcpToken is set in the config.
"""

import json
import os
import sys
import urllib.request

URL = os.environ.get("AIBUILD_MCP_URL", "http://127.0.0.1:25586/mcp")
TOKEN = os.environ.get("AIBUILD_MCP_TOKEN", "")


def rpc(method, params=None, rid=1):
    body = {"jsonrpc": "2.0", "id": rid, "method": method}
    if params is not None:
        body["params"] = params
    request = urllib.request.Request(URL, data=json.dumps(body).encode("utf-8"), method="POST")
    request.add_header("Content-Type", "application/json")
    request.add_header("Accept", "application/json, text/event-stream")
    if TOKEN:
        request.add_header("Authorization", "Bearer " + TOKEN)
    with urllib.request.urlopen(request, timeout=600) as response:
        return json.loads(response.read().decode("utf-8"))


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                       "clientInfo": {"name": "mcp_call", "version": "1"}})
    if sys.argv[1] == "list":
        for tool in rpc("tools/list")["result"]["tools"]:
            print(f"{tool['name']}: {tool['description']}")
        return 0

    arguments = json.loads(sys.argv[2]) if len(sys.argv) > 2 else {}
    reply = rpc("tools/call", {"name": sys.argv[1], "arguments": arguments})
    if "error" in reply:
        print("PROTOCOL ERROR:", reply["error"])
        return 1
    result = reply["result"]
    for piece in result["content"]:
        if piece["type"] == "text":
            print(piece["text"])
        else:
            print(f"[{piece['type']} {piece.get('mimeType')}, {len(piece.get('data', ''))} base64 chars]")
    return 1 if result.get("isError") else 0


if __name__ == "__main__":
    sys.exit(main())
