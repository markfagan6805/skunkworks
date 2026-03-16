package com.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.stream.Collectors;

/**
 * MCP (Model Context Protocol) Server implementation as a Java Servlet.
 *
 * Implements the MCP specification over HTTP (Streamable HTTP transport).
 * Handles JSON-RPC 2.0 requests at the /mcp endpoint.
 *
 * Supported MCP methods:
 *   - initialize       : Negotiate protocol version and capabilities
 *   - tools/list       : Enumerate available tools
 *   - tools/call       : Invoke a named tool
 *   - notifications/initialized : Acknowledge client ready (no-op)
 *
 * Available tools:
 *   - get_time         : Returns the current server date/time
 *   - echo             : Echoes back a message
 *   - add              : Adds two numbers together
 */
public class MCPServlet extends HttpServlet {

    private static final String PROTOCOL_VERSION = "2024-11-05";
    private static final ObjectMapper mapper = new ObjectMapper();

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");

        String body = request.getReader().lines().collect(Collectors.joining());
        JsonNode rpcRequest;
        try {
            rpcRequest = mapper.readTree(body);
        } catch (Exception e) {
            writeError(response, null, -32700, "Parse error", HttpServletResponse.SC_BAD_REQUEST);
            return;
        }

        JsonNode idNode = rpcRequest.get("id");
        String method = rpcRequest.path("method").asText("");
        JsonNode params = rpcRequest.path("params");

        // Notifications (no id) — process but do not respond
        if (idNode == null || idNode.isNull()) {
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
            return;
        }

        ObjectNode result;
        try {
            result = dispatch(method, params);
        } catch (MCPException e) {
            writeError(response, idNode, e.code, e.getMessage(), HttpServletResponse.SC_OK);
            return;
        }

        ObjectNode rpcResponse = mapper.createObjectNode();
        rpcResponse.put("jsonrpc", "2.0");
        rpcResponse.set("id", idNode);
        rpcResponse.set("result", result);

        response.setStatus(HttpServletResponse.SC_OK);
        mapper.writeValue(response.getWriter(), rpcResponse);
    }

    private ObjectNode dispatch(String method, JsonNode params) throws MCPException {
        switch (method) {
            case "initialize":
                return handleInitialize(params);
            case "tools/list":
                return handleToolsList();
            case "tools/call":
                return handleToolsCall(params);
            default:
                throw new MCPException(-32601, "Method not found: " + method);
        }
    }

    // -------------------------------------------------------------------------
    // MCP method handlers
    // -------------------------------------------------------------------------

    private ObjectNode handleInitialize(JsonNode params) throws MCPException {
        String clientVersion = params.path("protocolVersion").asText("");
        if (clientVersion.isEmpty()) {
            throw new MCPException(-32602, "Missing protocolVersion");
        }

        ObjectNode result = mapper.createObjectNode();
        result.put("protocolVersion", PROTOCOL_VERSION);

        ObjectNode capabilities = mapper.createObjectNode();
        capabilities.set("tools", mapper.createObjectNode());
        result.set("capabilities", capabilities);

        ObjectNode serverInfo = mapper.createObjectNode();
        serverInfo.put("name", "example-mcp-server");
        serverInfo.put("version", "1.0.0");
        result.set("serverInfo", serverInfo);

        return result;
    }

    private ObjectNode handleToolsList() {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode tools = mapper.createArrayNode();

        tools.add(buildToolSchema(
            "get_time",
            "Returns the current server date and time in ISO-8601 format.",
            mapper.createObjectNode()
        ));

        ObjectNode echoProps = mapper.createObjectNode();
        ObjectNode messageSchema = mapper.createObjectNode();
        messageSchema.put("type", "string");
        messageSchema.put("description", "The message to echo back.");
        echoProps.set("message", messageSchema);

        ObjectNode echoInput = mapper.createObjectNode();
        echoInput.put("type", "object");
        echoInput.set("properties", echoProps);
        ArrayNode echoRequired = mapper.createArrayNode();
        echoRequired.add("message");
        echoInput.set("required", echoRequired);
        tools.add(buildToolSchema("echo", "Echoes back the provided message.", echoInput));

        ObjectNode addProps = mapper.createObjectNode();
        ObjectNode aSchema = mapper.createObjectNode();
        aSchema.put("type", "number");
        aSchema.put("description", "First operand.");
        ObjectNode bSchema = mapper.createObjectNode();
        bSchema.put("type", "number");
        bSchema.put("description", "Second operand.");
        addProps.set("a", aSchema);
        addProps.set("b", bSchema);

        ObjectNode addInput = mapper.createObjectNode();
        addInput.put("type", "object");
        addInput.set("properties", addProps);
        ArrayNode addRequired = mapper.createArrayNode();
        addRequired.add("a");
        addRequired.add("b");
        addInput.set("required", addRequired);
        tools.add(buildToolSchema("add", "Adds two numbers and returns the result.", addInput));

        result.set("tools", tools);
        return result;
    }

    private ObjectNode handleToolsCall(JsonNode params) throws MCPException {
        String name = params.path("name").asText("");
        JsonNode args = params.path("arguments");

        if (name.isEmpty()) {
            throw new MCPException(-32602, "Missing tool name");
        }

        String text;
        switch (name) {
            case "get_time":
                text = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                break;
            case "echo":
                if (!args.has("message")) {
                    throw new MCPException(-32602, "Missing required argument: message");
                }
                text = args.get("message").asText();
                break;
            case "add":
                if (!args.has("a") || !args.has("b")) {
                    throw new MCPException(-32602, "Missing required arguments: a, b");
                }
                double sum = args.get("a").asDouble() + args.get("b").asDouble();
                text = String.valueOf(sum);
                break;
            default:
                throw new MCPException(-32602, "Unknown tool: " + name);
        }

        ObjectNode result = mapper.createObjectNode();
        ArrayNode content = mapper.createArrayNode();
        ObjectNode textContent = mapper.createObjectNode();
        textContent.put("type", "text");
        textContent.put("text", text);
        content.add(textContent);
        result.set("content", content);
        result.put("isError", false);
        return result;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private ObjectNode buildToolSchema(String name, String description, ObjectNode inputSchema) {
        ObjectNode tool = mapper.createObjectNode();
        tool.put("name", name);
        tool.put("description", description);
        if (inputSchema.isEmpty()) {
            ObjectNode emptySchema = mapper.createObjectNode();
            emptySchema.put("type", "object");
            emptySchema.set("properties", mapper.createObjectNode());
            tool.set("inputSchema", emptySchema);
        } else {
            tool.set("inputSchema", inputSchema);
        }
        return tool;
    }

    private void writeError(HttpServletResponse response, JsonNode id, int code, String message, int httpStatus)
            throws IOException {
        ObjectNode rpcError = mapper.createObjectNode();
        rpcError.put("jsonrpc", "2.0");
        if (id != null) {
            rpcError.set("id", id);
        } else {
            rpcError.putNull("id");
        }
        ObjectNode error = mapper.createObjectNode();
        error.put("code", code);
        error.put("message", message);
        rpcError.set("error", error);

        response.setStatus(httpStatus);
        mapper.writeValue(response.getWriter(), rpcError);
    }

    private static class MCPException extends Exception {
        final int code;

        MCPException(int code, String message) {
            super(message);
            this.code = code;
        }
    }
}
