import { browser } from '$app/environment';

const DB_NAME = 'qloud-vault-db';
const STORE_NAME = 'keys';
const VAULT_KEY_ID = 'vaultKey';

function openKeyDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = window.indexedDB.open(DB_NAME, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE_NAME)) {
        db.createObjectStore(STORE_NAME);
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('Failed to open IndexedDB key store'));
  });
}

export async function saveVaultCryptoKey(key: CryptoKey): Promise<void> {
  if (!browser || typeof window.indexedDB === 'undefined') return;
  const db = await openKeyDb();
  try {
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(STORE_NAME, 'readwrite');
      tx.objectStore(STORE_NAME).put(key, VAULT_KEY_ID);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error ?? new Error('Failed to save CryptoKey in IndexedDB'));
    });
  } finally {
    db.close();
  }
}

export async function loadVaultCryptoKey(): Promise<CryptoKey | null> {
  if (!browser || typeof window.indexedDB === 'undefined') return null;
  const db = await openKeyDb();
  try {
    return await new Promise<CryptoKey | null>((resolve, reject) => {
      const tx = db.transaction(STORE_NAME, 'readonly');
      const req = tx.objectStore(STORE_NAME).get(VAULT_KEY_ID);
      req.onsuccess = () => {
        const res = req.result;
        resolve(typeof CryptoKey !== 'undefined' && res instanceof CryptoKey ? res : null);
      };
      req.onerror = () => reject(req.error ?? new Error('Failed to load CryptoKey from IndexedDB'));
    });
  } finally {
    db.close();
  }
}

export async function clearVaultCryptoKey(): Promise<void> {
  if (!browser || typeof window.indexedDB === 'undefined') return;
  const db = await openKeyDb();
  try {
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(STORE_NAME, 'readwrite');
      tx.objectStore(STORE_NAME).delete(VAULT_KEY_ID);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error ?? new Error('Failed to clear CryptoKey from IndexedDB'));
    });
  } finally {
    db.close();
  }
}
