import { Client, type IMessage, type StompSubscription } from '@stomp/stompjs';
import { onSessionRefreshed } from '@/lib/api/client';

/**
 * One STOMP connection per page over native WebSocket at `/ws` (ARCHITECTURE §6.3). The handshake carries the
 * HttpOnly auth cookie; the server checks the Origin allow-list. Subscriptions are re-established after every
 * reconnect.
 */

type Handler = (body: unknown) => void;

let client: Client | null = null;
const handlers = new Map<string, Set<Handler>>();
const active = new Map<string, StompSubscription>();
const connectionListeners = new Set<(connected: boolean) => void>();

function wsUrl(): string {
  const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws';
  return `${scheme}://${window.location.host}/ws`;
}

function attach(destination: string): void {
  if (!client?.connected || active.has(destination)) {
    return;
  }
  const subscription = client.subscribe(destination, (message: IMessage) => {
    let body: unknown;
    try {
      body = JSON.parse(message.body);
    } catch {
      return;
    }
    handlers.get(destination)?.forEach((handler) => handler(body));
  });
  active.set(destination, subscription);
}

/**
 * Re-handshakes with the current cookies; subscriptions are restored in onConnect. Runs after every session refresh,
 * because the server checks the access token captured at the handshake on each frame.
 */
export function reconnect(): void {
  if (client?.active) {
    client.forceDisconnect();
  }
}

onSessionRefreshed(reconnect);

export function connect(): Client {
  if (client) {
    return client;
  }
  client = new Client({
    brokerURL: wsUrl(),
    reconnectDelay: 2_000,
    heartbeatIncoming: 10_000,
    heartbeatOutgoing: 10_000,
    onConnect: () => {
      active.clear();
      handlers.forEach((_, destination) => attach(destination));
      connectionListeners.forEach((listener) => listener(true));
    },
    onWebSocketClose: () => {
      active.clear();
      connectionListeners.forEach((listener) => listener(false));
    },
    onStompError: (frame) => console.warn('STOMP error', frame.headers['message']),
  });
  client.activate();
  return client;
}

export function subscribe(destination: string, handler: Handler): () => void {
  connect();
  let set = handlers.get(destination);
  if (!set) {
    set = new Set();
    handlers.set(destination, set);
  }
  set.add(handler);
  attach(destination);
  return () => {
    set.delete(handler);
    if (set.size === 0) {
      handlers.delete(destination);
      active.get(destination)?.unsubscribe();
      active.delete(destination);
    }
  };
}

/** @return false when not connected (the caller keeps working over HTTP). */
export function send(destination: string, body: unknown): boolean {
  if (!client?.connected) {
    return false;
  }
  client.publish({ destination, body: JSON.stringify(body) });
  return true;
}

export function onConnectionChange(listener: (connected: boolean) => void): () => void {
  connectionListeners.add(listener);
  listener(client?.connected ?? false);
  return () => connectionListeners.delete(listener);
}

/**
 * Resolves true once a STOMP CONNECT succeeds within `timeoutMs` (System Check step 2). Uses a throwaway client so
 * it does not disturb the page's connection.
 */
export function probe(timeoutMs = 5_000): Promise<boolean> {
  return new Promise((resolve) => {
    const test = new Client({ brokerURL: wsUrl(), reconnectDelay: 0 });
    const timer = setTimeout(() => {
      void test.deactivate();
      resolve(false);
    }, timeoutMs);
    test.onConnect = () => {
      clearTimeout(timer);
      void test.deactivate();
      resolve(true);
    };
    test.onWebSocketError = () => {
      clearTimeout(timer);
      void test.deactivate();
      resolve(false);
    };
    test.activate();
  });
}

export function disconnect(): void {
  void client?.deactivate();
  client = null;
  active.clear();
}
