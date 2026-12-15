#!/usr/bin/env node
// Server for the OpenAI Responses API and the Anthropic Messages API whose
// answers come from `claude -p`. It lets the recorder in this directory produce
// recordings on a machine that has Claude Code and no provider key:
//
//   PORT=18400 node tests/integration/llmReplay/claudeUpstream.mjs
//   OPENAI_API_KEY=unused OPENAI_BASE_URL=http://127.0.0.1:18400/v1 \
//   ANTHROPIC_API_KEY=unused ANTHROPIC_BASE_URL=http://127.0.0.1:18400/v1 \
//     OPIK_TEST_LLM_RECORD=true npm run test:integration
//
// Only the text of each answer is a model's, and there are no token
// log-probabilities. The provider envelope around it is written here, so these
// recordings say nothing about OpenAI's or Anthropic's wire format; each one is
// marked as such (OpenAI: metadata.recorded_from, Anthropic: id). Recording
// with a real key replaces them.
import { spawn } from "node:child_process";
import http from "node:http";
import process from "node:process";

const PORT = Number(process.env.PORT ?? 0);
const MODEL = process.env.CLAUDE_MODEL ?? "haiku";
const CONCURRENCY = Number(process.env.CONCURRENCY ?? 6);
const CWD = process.env.CLAUDE_CWD ?? process.cwd();
const HOST = process.env.HOST ?? "127.0.0.1";

let running = 0;
const waiting = [];
async function limited(task) {
  if (running >= CONCURRENCY)
    await new Promise((resolve) => waiting.push(resolve));
  running++;
  try {
    return await task();
  } finally {
    running--;
    waiting.shift()?.();
  }
}

// The declared media type is not always the real one: go by the first bytes.
const MAGIC = [
  ["UklGR", "image/webp"],
  ["/9j/", "image/jpeg"],
  ["iVBOR", "image/png"],
  ["R0lGOD", "image/gif"],
];

function imageBlock(url) {
  const data = /^data:([^;]+);base64,(.*)$/s.exec(url ?? "");
  if (data) {
    if (!data[2]) return undefined;
    const media_type =
      MAGIC.find(([prefix]) => data[2].startsWith(prefix))?.[1] ?? data[1];
    return {
      type: "image",
      source: { type: "base64", media_type, data: data[2] },
    };
  }
  return url ? { type: "image", source: { type: "url", url } } : undefined;
}

// Responses API input -> one system prompt and one list of Claude content blocks.
function translate(request) {
  const system = [];
  const turns = [];
  if (request.instructions) system.push(request.instructions);
  const items =
    typeof request.input === "string"
      ? [{ role: "user", content: request.input }]
      : (request.input ?? []);
  for (const item of items) {
    const parts =
      typeof item.content === "string"
        ? [{ type: "input_text", text: item.content }]
        : (item.content ?? []);
    if (item.role === "system" || item.role === "developer") {
      system.push(parts.map((part) => part.text ?? "").join("\n"));
      continue;
    }
    turns.push({
      role: item.role ?? "user",
      blocks: parts
        .map((part) =>
          part.type === "input_image"
            ? imageBlock(part.image_url)
            : { type: "text", text: part.text ?? "" },
        )
        .filter(Boolean),
    });
  }
  const single = turns.length === 1;
  const blocks = turns.flatMap((turn) =>
    single
      ? turn.blocks
      : [
          {
            type: "text",
            text: `${turn.role === "assistant" ? "Assistant" : "User"}:`,
          },
          ...turn.blocks,
        ],
  );
  return {
    system: system.join("\n\n") || "You are a helpful assistant.",
    blocks,
  };
}

function askClaude({ system, blocks }, schema, jsonOnly) {
  return limited(
    () =>
      new Promise((resolve, reject) => {
        const args = [
          "-p",
          "--model",
          MODEL,
          "--tools",
          "",
          "--strict-mcp-config",
          "--setting-sources",
          "",
          "--no-session-persistence",
          "--input-format",
          "stream-json",
          "--output-format",
          "stream-json",
          "--verbose",
          "--system-prompt",
          jsonOnly
            ? `${system}\n\nReply with a single JSON object and nothing else.`
            : system,
        ];
        if (schema) args.push("--json-schema", JSON.stringify(schema));
        const child = spawn("claude", args, {
          cwd: CWD,
          stdio: ["pipe", "pipe", "pipe"],
        });
        let out = "";
        let err = "";
        child.stdout.on("data", (chunk) => (out += chunk));
        child.stderr.on("data", (chunk) => (err += chunk));
        child.on("error", reject);
        child.on("close", (code) => {
          const result = out
            .split("\n")
            .filter(Boolean)
            .map((line) => {
              try {
                return JSON.parse(line);
              } catch {
                return null;
              }
            })
            .find((message) => message?.type === "result");
          if (!result || result.is_error) {
            return reject(
              new Error(
                `claude -p failed (exit ${code}): ${result?.result ?? err.slice(0, 300)}`,
              ),
            );
          }
          // claude -p sometimes names its working folder; keep local paths out of recordings.
          const text = (
            schema && result.structured_output !== undefined
              ? JSON.stringify(result.structured_output)
              : result.result
          ).replaceAll(CWD, ".");
          resolve({
            text,
            outputTokens: result.usage?.output_tokens ?? 0,
            model: Object.keys(result.modelUsage ?? {})[0] ?? MODEL,
          });
        });
        child.stdin.end(
          `${JSON.stringify({ type: "user", message: { role: "user", content: blocks } })}\n`,
        );
      }),
  );
}

let counter = 0;
async function responses(request) {
  const format = request.text?.format;
  const schema = format?.type === "json_schema" ? format.schema : undefined;
  const prompt = translate(request);
  const answer = await askClaude(
    prompt,
    schema,
    format?.type === "json_object",
  );
  const inputTokens = Math.ceil(JSON.stringify(request.input ?? "").length / 4);
  return {
    id: `resp_claude_p_${++counter}`,
    object: "response",
    created_at: Math.floor(Date.now() / 1000),
    status: "completed",
    model: request.model,
    error: null,
    incomplete_details: null,
    service_tier: "default",
    metadata: {
      recorded_from: `claude -p (${answer.model}); the OpenAI envelope is synthetic`,
    },
    output: [
      {
        type: "message",
        id: `msg_claude_p_${counter}`,
        status: "completed",
        role: "assistant",
        content: [
          {
            type: "output_text",
            text: answer.text,
            annotations: [],
            logprobs: [],
          },
        ],
      },
    ],
    usage: {
      input_tokens: inputTokens,
      input_tokens_details: { cached_tokens: 0 },
      output_tokens: answer.outputTokens,
      output_tokens_details: { reasoning_tokens: 0 },
      total_tokens: inputTokens + answer.outputTokens,
    },
  };
}

// Anthropic Messages API: the content blocks are Claude's own already.
function translateMessages(request) {
  const system = Array.isArray(request.system)
    ? request.system.map((block) => block.text ?? "").join("\n")
    : (request.system ?? "");
  const turns = (request.messages ?? []).map((message) => ({
    role: message.role,
    blocks:
      typeof message.content === "string"
        ? [{ type: "text", text: message.content }]
        : message.content.filter(
            (block) => block.type === "text" || block.type === "image",
          ),
  }));
  const single = turns.length === 1;
  return {
    system: system || "You are a helpful assistant.",
    blocks: turns.flatMap((turn) =>
      single
        ? turn.blocks
        : [
            {
              type: "text",
              text: `${turn.role === "assistant" ? "Assistant" : "User"}:`,
            },
            ...turn.blocks,
          ],
    ),
  };
}

async function messages(request) {
  // Structured output comes either as a forced tool call or as output_format
  const tool =
    request.tool_choice?.type === "tool"
      ? request.tools?.find((t) => t.name === request.tool_choice.name)
      : undefined;
  const schema =
    tool?.input_schema ??
    (request.output_format?.type === "json_schema"
      ? request.output_format.schema
      : undefined);
  const answer = await askClaude(translateMessages(request), schema, false);
  const inputTokens = Math.ceil(
    JSON.stringify(request.messages ?? "").length / 4,
  );
  const id = `msg_claude_p_${++counter}_envelope_is_synthetic`;
  return {
    id,
    type: "message",
    role: "assistant",
    model: request.model,
    content: tool
      ? [
          {
            type: "tool_use",
            id: `toolu_claude_p_${counter}`,
            name: tool.name,
            input: JSON.parse(answer.text),
          },
        ]
      : [{ type: "text", text: answer.text }],
    stop_reason: tool ? "tool_use" : "end_turn",
    stop_sequence: null,
    usage: { input_tokens: inputTokens, output_tokens: answer.outputTokens },
  };
}

const server = http.createServer((req, res) => {
  let body = "";
  req.on("data", (chunk) => (body += chunk));
  req.on("end", async () => {
    const send = (status, value) => {
      res.writeHead(status, { "content-type": "application/json" });
      res.end(JSON.stringify(value));
    };
    try {
      if (req.method === "POST" && req.url?.endsWith("/responses"))
        return send(200, await responses(JSON.parse(body)));
      if (req.method === "POST" && req.url?.endsWith("/messages"))
        return send(200, await messages(JSON.parse(body)));
      console.error(`no route: ${req.method} ${req.url}`);
      send(501, {
        error: {
          message: `claude-upstream: no route for ${req.method} ${req.url}`,
        },
      });
    } catch (error) {
      if (!error.status) console.error(String(error));
      send(error.status ?? 502, { error: { message: String(error) } });
    }
  });
});
server.listen(PORT, HOST, () =>
  console.info(`listening http://${HOST}:${server.address().port}/v1`),
);
