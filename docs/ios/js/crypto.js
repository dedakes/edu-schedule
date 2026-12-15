/*
 * 课表助手 · 网页版 —— 账号密码的本地加密
 *
 * 明文只在这个模块里短暂出现：localStorage 里永远只有密文（AES-GCM），
 * 密钥是随机生成的 CryptoKey，存在 IndexedDB 且 extractable=false，
 * 所以导不出密钥、也没法从密文反推。
 *
 * 能防住：别人翻到浏览器备份 / 打开开发者工具看 localStorage。
 * 防不住：手机已解锁、人已经能直接操作这个网页。
 */
(function (root) {
  'use strict';

  var DB_NAME = 'keschedule.crypto';
  var STORE = 'keys';
  var KEY_ID = 'device-key';
  var LS_KEY = 'keschedule.cred.v1';

  function hasCrypto() {
    return typeof crypto !== 'undefined' && crypto.subtle && typeof indexedDB !== 'undefined';
  }

  function b64(buf) {
    var bytes = new Uint8Array(buf);
    var bin = '';
    for (var i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }

  function unb64(text) {
    var bin = atob(text);
    var bytes = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return bytes;
  }

  function openDb() {
    return new Promise(function (resolve, reject) {
      var req = indexedDB.open(DB_NAME, 1);
      req.onupgradeneeded = function () {
        if (!req.result.objectStoreNames.contains(STORE)) req.result.createObjectStore(STORE);
      };
      req.onsuccess = function () { resolve(req.result); };
      req.onerror = function () { reject(req.error); };
    });
  }

  function idbGet(key) {
    return openDb().then(function (db) {
      return new Promise(function (resolve, reject) {
        var tx = db.transaction(STORE, 'readonly');
        var req = tx.objectStore(STORE).get(key);
        req.onsuccess = function () { resolve(req.result || null); };
        req.onerror = function () { reject(req.error); };
      });
    });
  }

  function idbSet(key, value) {
    return openDb().then(function (db) {
      return new Promise(function (resolve, reject) {
        var tx = db.transaction(STORE, 'readwrite');
        tx.objectStore(STORE).put(value, key);
        tx.oncomplete = function () { resolve(true); };
        tx.onerror = function () { reject(tx.error); };
      });
    });
  }

  function getKey(create) {
    return idbGet(KEY_ID).then(function (key) {
      if (key) return key;
      if (!create) return null;
      return crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt'])
        .then(function (fresh) {
          return idbSet(KEY_ID, fresh).then(function () { return fresh; });
        });
    });
  }

  /** 存 {username, password}，只落密文。 */
  function save(username, password) {
    if (!hasCrypto()) {
      // 老浏览器没有 WebCrypto：宁可不存密码，也不留明文
      try { localStorage.removeItem(LS_KEY); } catch (e) { /* 忽略 */ }
      return Promise.resolve({ ok: false, reason: 'unsupported' });
    }
    return getKey(true).then(function (key) {
      var iv = crypto.getRandomValues(new Uint8Array(12));
      var plain = new TextEncoder().encode(JSON.stringify({
        u: String(username || ''),
        p: String(password || '')
      }));
      return crypto.subtle.encrypt({ name: 'AES-GCM', iv: iv }, key, plain).then(function (ct) {
        try {
          localStorage.setItem(LS_KEY, JSON.stringify({ v: 1, iv: b64(iv), ct: b64(ct) }));
        } catch (e) {
          // 无痕模式、存储满：不存就不存，但不能静默失败
          return { ok: false, reason: 'storage' };
        }
        return { ok: true };
      }).catch(function () {
        return { ok: false, reason: 'crypto' };
      });
    }).catch(function () {
      return { ok: false, reason: 'key' };
    });
  }

  /** 读回 {username, password}；没有或解不开返回 null。 */
  function load() {
    var raw;
    try { raw = localStorage.getItem(LS_KEY); } catch (e) { return Promise.resolve(null); }
    if (!raw) return Promise.resolve(null);
    var box;
    try { box = JSON.parse(raw); } catch (e) { return Promise.resolve(null); }
    if (!box || !box.iv || !box.ct) return Promise.resolve(null);
    if (!hasCrypto()) return Promise.resolve(null);

    return getKey(false).then(function (key) {
      if (!key) return null;
      return crypto.subtle.decrypt(
        { name: 'AES-GCM', iv: unb64(box.iv) },
        key,
        unb64(box.ct)
      ).then(function (plain) {
        var obj = JSON.parse(new TextDecoder().decode(plain));
        return { username: obj.u || '', password: obj.p || '' };
      });
    }).catch(function () { return null; });
  }

  function clear() {
    try { localStorage.removeItem(LS_KEY); } catch (e) { /* 忽略 */ }
    return Promise.resolve(true);
  }

  function hasStored() {
    try { return !!localStorage.getItem(LS_KEY); } catch (e) { return false; }
  }

  root.KSCrypto = {
    save: save,
    load: load,
    clear: clear,
    hasStored: hasStored,
    supported: hasCrypto
  };
})(window);
