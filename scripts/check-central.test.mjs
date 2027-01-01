import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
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

const publicRoot = 'https://repo.maven.apache.org/maven2/';
const digest = data => createHash('sha256').update(data).digest('hex');
function bytesFixture(version) {
    const modules = [
        'core', 'runtime', 'scan-api', 'scan-reflections', 'metrics-spring',
        'spring-common', 'spring-boot2', 'spring-boot3', 'spring-boot4'
    ];
    if (version === '0.17.0') modules.push('test');
    return Object.fromEntries(modules.flatMap(suffix => {
        const id = 'hazelcast-toolkit-' + suffix;
        return ['pom', 'jar'].map(extension => {
            const path = `io/github/javaquasar/${id}/${version}/${id}-${version}.${extension}`;
            return [path, { sha256: digest(path), size: Buffer.byteLength(path) }];
        });
    }));
}

test('requires a direct GET and exact bytes for each versioned POM and main JAR', async () => {
    for (const [version, count] of [['0.12.3', 18], ['0.17.0', 20]]) {
        const expected = bytesFixture(version);
        const seen = new Set();
        const result = await central.verifyPublicBytes(version, expected, {
            request: async (url, options) => {
                assert.equal(options.method, 'GET');
                assert.equal(options.redirect, 'manual');
                assert.ok(options.signal instanceof AbortSignal);
                assert.ok(url.startsWith(publicRoot));
                const path = url.slice(publicRoot.length);
                assert.ok(expected[path]);
                assert.ok(!seen.has(path));
                seen.add(path);
                return new Response(path);
            }
        });
        assert.equal(seen.size, count);
        assert.deepEqual(result, { repository: publicRoot, version, files: expected });
        delete expected[Object.keys(expected)[0]];
        await assert.rejects(central.verifyPublicBytes(version, expected, {
            request: async () => assert.fail('Unexpected GET with an incomplete inventory')
        }), /inventory/);
    }
});

test('retries only pending transient failures including incomplete body reads', async () => {
    const version = '0.17.0';
    const expected = bytesFixture(version);
    const paths = Object.keys(expected);
    const seen = new Map();
    let delays = 0;
    await central.verifyPublicBytes(version, expected, {
        attempts: 2, delay: async () => { delays++; }, log: () => {},
        request: async url => {
            const path = url.slice(publicRoot.length);
            seen.set(path, (seen.get(path) ?? 0) + 1);
            if (seen.get(path) === 1) {
                if (path === paths[0]) return new Response(null, { status: 404 });
                if (path === paths[1]) return new Response(null, { status: 429 });
                if (path === paths[2]) throw new DOMException('timeout', 'TimeoutError');
                if (path === paths[3]) {
                    return new Response(new ReadableStream({
                        start(controller) { controller.error(new TypeError('connection lost')); }
                    }));
                }
            }
            return new Response(path);
        }
    });
    assert.equal(delays, 1);
    assert.deepEqual(paths.map(path => seen.get(path)), [2, 2, 2, 2, ...Array(16).fill(1)]);
});

test('reports missing, mismatched and unavailable paths separately without retrying wrong bytes', async () => {
    const version = '0.17.0';
    const expected = bytesFixture(version);
    const [missing, wrong, unavailable] = Object.keys(expected);
    const counts = {};
    await assert.rejects(central.verifyPublicBytes(version, expected, {
        attempts: 2, delay: async () => {}, log: () => {},
        request: async url => {
            const path = url.slice(publicRoot.length);
            counts[path] = (counts[path] ?? 0) + 1;
            if (path === missing) return new Response(null, { status: 404 });
            if (path === wrong) return new Response('x'.repeat(expected[path].size));
            if (path === unavailable) return new Response(null, { status: 503 });
            return new Response(path);
        }
    }), error => error.message.includes('Missing on Maven Central: ' + missing) &&
        error.message.includes('SHA-256 mismatch: ' + wrong) &&
        error.message.includes('Unavailable on Maven Central: ' + unavailable));
    assert.deepEqual([counts[missing], counts[wrong], counts[unavailable]], [2, 1, 2]);
});

test('rejects redirects and non-200 success statuses without retrying them', async () => {
    const version = '0.17.0';
    const expected = bytesFixture(version);
    for (const [response, pattern] of [
        [Response.redirect('https://example.invalid/'), /HTTP 302/],
        [{ status: 200, redirected: true }, /redirect/i],
        [new Response(null, { status: 204 }), /HTTP 204/]
    ]) {
        let calls = 0;
        await assert.rejects(central.verifyPublicBytes(version, expected, {
            attempts: 2, delay: async () => assert.fail('Unexpected retry'),
            request: async () => { calls++; return response; }
        }), pattern);
        assert.equal(calls, 20);
    }
});

test('verify-bytes CLI reads the inventory from stdin and returns JSON', () => {
    const script = fileURLToPath(new URL('./check-central.mjs', import.meta.url));
    const mock = `globalThis.fetch = async url => new Response(url.slice(${publicRoot.length}));`;
    const version = '0.17.0';
    const expected = bytesFixture(version);
    const result = spawnSync(process.execPath, [
        '--import', `data:text/javascript,${encodeURIComponent(mock)}`, script, version, '--verify-bytes'
    ], { input: JSON.stringify(expected), encoding: 'utf8', timeout: 5000 });
    assert.ifError(result.error);
    assert.equal(result.status, 0, result.stderr);
    assert.deepEqual(JSON.parse(result.stdout), { repository: publicRoot, version, files: expected });
});
