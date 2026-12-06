import type { ServerResponse } from 'node:http';

export class SseHub {
  private readonly clients = new Map<string, Set<ServerResponse>>();
  private readonly timer: NodeJS.Timeout;

  constructor(heartbeatMs = 30_000) {
    // Cloudflare Tunnel drops idle responses around ~100s; send comment heartbeat every 30s.
    this.timer = setInterval(() => {
      for (const set of this.clients.values()) {
        for (const res of set) {
          res.write(': heartbeat\n\n');
        }
      }
    }, heartbeatMs);
    this.timer.unref();
  }

  subscribe(accountUuid: string, res: ServerResponse): () => void {
    let set = this.clients.get(accountUuid);
    if (!set) {
      set = new Set();
      this.clients.set(accountUuid, set);
    }
    set.add(res);
    return () => {
      set?.delete(res);
      if (set && set.size === 0) {
        this.clients.delete(accountUuid);
      }
    };
  }

  broadcast(accountUuid: string, event: unknown): void {
    const set = this.clients.get(accountUuid);
    if (!set) return;
    const line = `data: ${JSON.stringify(event)}\n\n`;
    for (const res of set) {
      res.write(line);
    }
  }

  close(): void {
    clearInterval(this.timer);
    for (const set of this.clients.values()) {
      for (const res of set) {
        res.end();
      }
    }
    this.clients.clear();
  }
}
