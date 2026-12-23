import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import * as central from './check-central.mjs';

const { checkCentral } = central;

test('test starter joins both Central checks at 0.17 without changing historical releases', async () => {
    for (const [version, count] of [['0.16.0', 18], ['0.17.0', 20], ['0.18.1', 20], ['1.0.0', 20]]) {
        const absent = [];
        const published = [];
        await central.assertUnpublished(version, {
            request: async url => { absent.push(url); return { status: 404 }; }
        });
        await checkCentral(version, {
            request: async url => { published.push(url); return { ok: true }; }, log: () => {}
        });
        assert.deepEqual(absent, published);
        assert.equal(new Set(published).size, count);
        assert.equal(published.filter(url => url.includes('/hazelcast-toolkit-test/')).length, count - 18);
    }
});

test('requires a direct 404 for all nine public POMs and JARs', async () => {
    const urls = [];
    await central.assertUnpublished('0.14.0', {
        request: async (url, options) => {
            assert.equal(options.method, 'HEAD');
            assert.equal(options.redirect, 'manual');
            assert.ok(options.signal instanceof AbortSignal);
            urls.push(url);
            return { status: 404 };
        }
    });
    const expected = [
        'core', 'runtime', 'scan-api', 'scan-reflections', 'metrics-spring',
        'spring-common', 'spring-boot2', 'spring-boot3', 'spring-boot4'
    ].flatMap(module => ['pom', 'jar'].map(extension => {
        const id = `hazelcast-toolkit-${module}`;
        return `https://repo.maven.apache.org/maven2/io/github/javaquasar/${id}/0.14.0/${id}-0.14.0.${extension}`;
    }));
    assert.deepEqual(urls.sort(), expected.sort());
});

test('rejects complete publication and a single published artifact', async () => {
    for (const published of [() => true, url => url.endsWith('spring-boot4-0.14.0.jar')]) {
        await assert.rejects(central.assertUnpublished('0.14.0', {
            request: async url => ({ status: published(url) ? 200 : 404 })
        }), /HTTP 200.*hazelcast-toolkit-.*\.(pom|jar)/);
    }
});

test('fails closed without retrying redirects, other HTTP errors or network failures', async () => {
    for (const status of [301, 302, 307, 403, 429, 500, 503]) {
        let calls = 0;
        await assert.rejects(central.assertUnpublished('0.14.0', {
            request: async () => { calls++; return { status }; }
        }), new RegExp(`HTTP ${status}`));
        assert.equal(calls, 1);
    }
    await assert.rejects(central.assertUnpublished('0.14.0', {
        request: async () => ({ status: 404, redirected: true })
    }), /redirect/i);
    for (const error of [new TypeError('fetch failed'), new DOMException('timeout', 'TimeoutError')]) {
        await assert.rejects(central.assertUnpublished('0.14.0', {
            request: async () => { throw error; }
        }), error);
    }
});

test('rejects invalid and snapshot versions without requesting Central', async () => {
    for (const version of [undefined, 'v0.14.0', '0.14.0\n', '0.14.0-01', '0.14.0-SNAPSHOT', '0.14.0-snapshot']) {
        await assert.rejects(central.assertUnpublished(version, {
            request: async () => assert.fail('Unexpected request')
        }), /release version/);
    }
});

test('CLI selects absence verification without changing the existing modes', () => {
    const script = fileURLToPath(new URL('./check-central.mjs', import.meta.url));
    function run(flags, status) {
        const mock = `globalThis.fetch = async () => new Response(null, { status: ${status} });`;
        const result = spawnSync(process.execPath, [
            '--import', `data:text/javascript,${encodeURIComponent(mock)}`, script, '0.14.0', ...flags
        ], { encoding: 'utf8', timeout: 5000 });
        assert.ifError(result.error);
        return result;
    }

    const absent = run(['--require-absent'], 404);
    assert.equal(absent.status, 0, absent.stderr);
    assert.match(absent.stdout, /absent/i);
    const published = run(['--require-absent'], 200);
    assert.equal(published.status, 1);
    assert.match(published.stderr, /HTTP 200/);
    assert.equal(run([], 200).status, 0);
    assert.equal(run([], 404).status, 1);
    assert.equal(run(['--wait'], 200).status, 0);
    const conflicting = run(['--require-absent', '--wait'], 404);
    assert.equal(conflicting.status, 1);
    assert.match(conflicting.stderr, /cannot be combined/);
});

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
