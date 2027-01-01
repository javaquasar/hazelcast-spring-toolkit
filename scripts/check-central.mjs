import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';
import { SEMVER_PATTERN } from './validate-release-notes.mjs';

const baseModules = [
    'core', 'runtime', 'scan-api', 'scan-reflections', 'metrics-spring',
    'spring-common', 'spring-boot2', 'spring-boot3', 'spring-boot4'
];
const repository = 'https://repo.maven.apache.org/maven2/';
const groupPath = 'io/github/javaquasar/';
const centralBaseUrl = repository + groupPath;
const publicAttempts = 10;

function modulesFor(version) {
    const [major, minor] = version.split('.').map(Number);
    return major > 0 || minor >= 17 ? [...baseModules, 'test'] : baseModules;
}

function artifactPaths(version) {
    return modulesFor(version).flatMap(name => {
        const id = 'hazelcast-toolkit-' + name;
        return ['pom', 'jar'].map(ext => `${id}/${version}/${id}-${version}.${ext}`);
    });
}

function requireReleaseVersion(version) {
    const leadingZeroPrerelease = /^\d+\.\d+\.\d+-(?:[\w-]+\.)*0\d+(?=[.+]|$)/;
    if (typeof version !== 'string' || version !== version.trim() ||
        !SEMVER_PATTERN.test(version) || /snapshot/i.test(version) ||
        leadingZeroPrerelease.test(version)) {
        throw new Error('Expected a release version');
    }
}

export async function assertUnpublished(version, { request = fetch } = {}) {
    requireReleaseVersion(version);
    for (const path of artifactPaths(version)) {
        const response = await request(centralBaseUrl + path, {
            method: 'HEAD', redirect: 'manual', signal: AbortSignal.timeout(10000)
        });
        if (response.redirected) {
            throw new Error(`Central redirected the request for ${path}`);
        }
        if (response.status !== 404) {
            throw new Error(`Central returned HTTP ${response.status} for ${path}; expected 404`);
        }
    }
}

export async function checkCentral(version, { request = fetch, attempts = 1, delay = sleep, log = console.log } = {}) {
    if (!SEMVER_PATTERN.test(version) || version.includes('SNAPSHOT')) {
        throw new Error('Expected a release version');
    }
    const pending = new Set(artifactPaths(version));
    for (let attempt = 1; attempt <= attempts; attempt++) {
        for (const path of pending) {
            const url = centralBaseUrl + path;
            let response;
            try {
                response = await request(url, { method: 'HEAD', signal: AbortSignal.timeout(10000) });
            } catch (error) {
                if (attempt === attempts || !(error instanceof TypeError || error.name === 'TimeoutError')) {
                    throw error;
                }
                log(`Request failed for ${path}: ${error.message}`);
                break;
            }
            if (response.ok) {
                pending.delete(path);
            } else if (attempt < attempts && (response.status === 429 || response.status >= 500)) {
                log(`Central returned HTTP ${response.status} for ${path}`);
                break;
            } else if (response.status !== 404) {
                throw new Error(`Central returned HTTP ${response.status} for ${path}`);
            }
        }
        if (!pending.size) {
            log(`Verified ${modulesFor(version).length} POMs and JARs for ${version} on Maven Central.`);
            return;
        }
        if (attempt < attempts) {
            log(`Waiting for ${pending.size} files on Maven Central.`);
            await delay(60000);
        }
    }
    throw new Error('Missing on Maven Central: ' + [...pending].join(', '));
}

async function comparePublicFile(path, { sha256, size }, request) {
    const url = repository + path;
    const response = await request(url, {
        method: 'GET', redirect: 'manual', signal: AbortSignal.timeout(10000), cache: 'no-store'
    });
    if (response.redirected || (response.url && response.url !== url) || response.status !== 200) {
        await response.body?.cancel().catch(() => {});
        if (response.redirected || (response.url && response.url !== url)) {
            return ['rejected', 'redirected request'];
        }
        const status = response.status;
        const kind = status === 404 ? 'missing' : (status === 429 || (status >= 500 && status < 600))
            ? 'unavailable' : 'rejected';
        return [kind, `HTTP ${status}`];
    }

    const hash = createHash('sha256');
    let length = 0;
    for await (const chunk of response.body ?? []) {
        length += chunk.length;
        if (length > size) return ['mismatch', `response exceeds signed ZIP size (${size} bytes)`];
        hash.update(chunk);
    }
    const actual = hash.digest('hex');
    return length === size && actual === sha256 ? ['verified']
        : ['mismatch', `expected ${sha256}, got ${actual} (${length} bytes)`];
}

export async function verifyPublicBytes(version, expected, {
    request = fetch, attempts = publicAttempts, delay = sleep, log = console.error
} = {}) {
    requireReleaseVersion(version);
    const paths = artifactPaths(version).map(path => groupPath + path);
    if (!expected || typeof expected !== 'object' || Object.keys(expected).length !== paths.length ||
        paths.some(path => !Object.hasOwn(expected, path) ||
            typeof expected[path]?.sha256 !== 'string' || !/^[0-9a-f]{64}$/.test(expected[path].sha256) ||
            !Number.isSafeInteger(expected[path]?.size) || expected[path].size <= 0)) {
        throw new Error('Unexpected public POM/JAR inventory');
    }
    if (!Number.isInteger(attempts) || attempts < 1 || attempts > publicAttempts) {
        throw new Error(`Expected 1-${publicAttempts} public verification attempts`);
    }

    let pending = paths;
    const results = new Map();
    for (let attempt = 1; pending.length; attempt++) {
        const round = await Promise.all(pending.map(async path => {
            try {
                return await comparePublicFile(path, expected[path], request);
            } catch (error) {
                if (!(error instanceof TypeError || error.name === 'TimeoutError')) throw error;
                return ['unavailable', error.message];
            }
        }));
        pending.forEach((path, index) => results.set(path, round[index]));
        pending = pending.filter(path => ['missing', 'unavailable'].includes(results.get(path)[0]));
        if (!pending.length || attempt === attempts) break;
        log(`Waiting for ${pending.length} Central files (attempt ${attempt}/${attempts}).`);
        await delay(30000);
    }
    const failures = [];
    for (const [kind, label] of [
        ['missing', 'Missing on Maven Central'], ['mismatch', 'SHA-256 mismatch'],
        ['unavailable', 'Unavailable on Maven Central'], ['rejected', 'Rejected Central response']
    ]) {
        const failed = paths.filter(path => results.get(path)[0] === kind);
        if (failed.length) failures.push(`${label}: ${failed.map(path => `${path} (${results.get(path)[1]})`).join(', ')}`);
    }
    if (failures.length) throw new Error(failures.join('\n'));
    return { repository, version, files: expected };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const [, , version, ...flags] = process.argv;
    const wait = flags.includes('--wait');
    if (flags.includes('--verify-bytes')) {
        if (flags.length !== 1) throw new Error('--verify-bytes cannot be combined with other options');
        try {
            console.log(JSON.stringify(await verifyPublicBytes(version, JSON.parse(readFileSync(0, 'utf8')))));
        } catch (error) {
            console.error(error.message);
            process.exitCode = 1;
        }
    } else if (flags.includes('--require-absent')) {
        if (wait) {
            throw new Error('--require-absent and --wait cannot be combined');
        }
        await assertUnpublished(version);
        console.log(`Verified ${modulesFor(version).length} POMs and JARs for ${version} are absent from Maven Central.`);
    } else {
        await checkCentral(version, { attempts: wait ? 20 : 1 });
    }
}
