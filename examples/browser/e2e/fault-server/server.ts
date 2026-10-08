import { createServer, type IncomingMessage, type ServerResponse } from 'node:http';
import { scripts } from './scripts.ts';

const PAGE_ORIGIN = 'http://localhost:4173';
const allowOrigin = { 'Access-Control-Allow-Origin': PAGE_ORIGIN };

type Logged = { method: string; path: string; headers: IncomingMessage['headers']; bodyLength: number };

/** Per `{script}/{instance}`: the request log, POST ordinal and the pending hold. */
type Instance = { log: Logged[]; posts: number; released: Promise<void>; release: () => void };
// A hold is one-shot per instance: once released, every later hold for that instance passes through.
const instances = new Map<string, Instance>();

function instanceFor(key: string): Instance {
  let found = instances.get(key);
  if (found === undefined) {
    let release!: () => void;
    const released = new Promise<void>((resolve) => (release = resolve));
    found = { log: [], posts: 0, released, release };
    instances.set(key, found);
  }
  return found;
}

const CHAT = /^\/(allowed|denied)\/([^/]+)\/([^/]+)\/v1\/chat\/completions$/;
const REQUESTS = /^\/__requests\/([^/]+)\/([^/]+)$/;
const RELEASE = /^\/__release\/([^/]+)\/([^/]+)$/;

async function readBody(req: IncomingMessage): Promise<number> {
  let length = 0;
  for await (const chunk of req) length += (chunk as Buffer).length;
  return length;
}

async function chat(req: IncomingMessage, res: ServerResponse, mode: string, scriptName: string, id: string) {
  const bodyLength = await readBody(req);
  const inst = instanceFor(`${scriptName}/${id}`);
  inst.log.push({ method: req.method ?? '', path: req.url ?? '', headers: req.headers, bodyLength });
  const cors = mode === 'allowed' ? allowOrigin : {};

  if (req.method === 'OPTIONS') {
    res
      .writeHead(
        204,
        mode === 'allowed'
          ? {
              ...allowOrigin,
              'Access-Control-Allow-Methods': 'POST',
              'Access-Control-Allow-Headers': 'authorization, content-type, accept',
              'Access-Control-Max-Age': '0',
            }
          : {},
      )
      .end();
    return;
  }
  if (req.method !== 'POST') {
    res.writeHead(405, cors).end();
    return;
  }
  const script = scripts[scriptName];
  if (script === undefined) {
    res.writeHead(500, { ...cors, 'Content-Type': 'text/plain' }).end(`unknown script ${scriptName}`);
    return;
  }
  const ordinal = inst.posts++;
  const frames = script.frames(ordinal);
  const holdAfter = script.holdAfter?.(ordinal);
  res.writeHead(200, { ...cors, 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache' });
  res.flushHeaders();
  for (const [i, frame] of frames.entries()) {
    if (i === holdAfter) await inst.released;
    res.write(frame);
  }
  if (holdAfter !== undefined && frames.length <= holdAfter) await inst.released;
  res.end();
}

createServer((req, res) => {
  const path = new URL(req.url ?? '/', 'http://127.0.0.1').pathname;
  const handle = async () => {
    let m: RegExpMatchArray | null;
    if (req.method === 'GET' && path === '/__health') {
      res.writeHead(200).end('ok');
    } else if ((m = path.match(CHAT))) {
      await chat(req, res, m[1], m[2], m[3]);
    } else if (req.method === 'GET' && (m = path.match(REQUESTS))) {
      const log = instances.get(`${m[1]}/${m[2]}`)?.log ?? [];
      res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(log));
    } else if (req.method === 'POST' && (m = path.match(RELEASE))) {
      instanceFor(`${m[1]}/${m[2]}`).release();
      res.writeHead(204).end();
    } else {
      res.writeHead(404, allowOrigin).end();
    }
  };
  handle().catch((e: unknown) => {
    console.error('fault-server:', e);
    if (!res.headersSent) res.writeHead(500, allowOrigin);
    res.end();
  });
}).listen(4174, '127.0.0.1', () => console.log('fault-server: http://127.0.0.1:4174'));
