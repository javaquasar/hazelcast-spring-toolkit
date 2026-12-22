import assert from 'node:assert/strict';
import test from 'node:test';
import { checkCentral } from './check-central.mjs';

test('polls only missing files until all nine Central modules have a POM and JAR', async () => {
    const requests = [];
    await checkCentral('0.13.0', {
        log: () => {},
        attempts: 2, delay: async ms => assert.equal(ms, 60000),
        request: async (url, options) => {
            assert.equal(options.method, 'HEAD');
            requests.push(url);
            return requests.length === 1 ? { status: 404 } : { ok: true };
        }
    });
    assert.equal(new Set(requests).size, 18);
    assert.equal(requests.length, 19);
    assert.equal(requests.at(-1), requests[0]);
    assert.ok(requests.includes('https://repo.maven.apache.org/maven2/io/github/javaquasar/hazelcast-toolkit-spring-boot4/0.13.0/hazelcast-toolkit-spring-boot4-0.13.0.jar'));
});

test('backs off on transient failures and stops at the configured limit', async () => {
    let calls = 0;
    const options = { attempts: 5, delay: async () => {}, log: () => {} };
    await checkCentral('0.13.0', {
        ...options,
        request: async () => {
            switch (++calls) {
                case 1: throw new TypeError('fetch failed');
                case 2: throw new DOMException('timeout', 'TimeoutError');
                case 3: return { status: 429 };
                case 4: return { status: 503 };
                default: return { ok: true };
            }
        }
    });
    assert.equal(calls, 22);
    calls = 0;
    await assert.rejects(checkCentral('0.13.0', {
        ...options,
        request: async () => { calls++; return { status: 503 }; }
    }), /HTTP 503/);
    assert.equal(calls, options.attempts);
});

test('distinguishes missing artifacts, invalid versions and repository errors', async () => {
    await assert.rejects(checkCentral('0.13.0-SNAPSHOT'), /release version/);
    await assert.rejects(checkCentral('0.13.0', { request: async () => ({ status: 404 }) }), /Missing on Maven Central/);
    await assert.rejects(checkCentral('0.13.0', { request: async () => ({ status: 429 }) }), /HTTP 429/);
});
