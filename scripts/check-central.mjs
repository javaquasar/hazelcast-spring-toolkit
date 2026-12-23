import { setTimeout as sleep } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';
import { SEMVER_PATTERN } from './validate-release-notes.mjs';

const baseModules = [
    'core', 'runtime', 'scan-api', 'scan-reflections', 'metrics-spring',
    'spring-common', 'spring-boot2', 'spring-boot3', 'spring-boot4'
];
const centralBaseUrl = 'https://repo.maven.apache.org/maven2/io/github/javaquasar/';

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

export async function assertUnpublished(version, { request = fetch } = {}) {
    const leadingZeroPrerelease = /^\d+\.\d+\.\d+-(?:[\w-]+\.)*0\d+(?=[.+]|$)/;
    if (typeof version !== 'string' || version !== version.trim() ||
        !SEMVER_PATTERN.test(version) || /snapshot/i.test(version) ||
        leadingZeroPrerelease.test(version)) {
        throw new Error('Expected a release version');
    }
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

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const [, , version, ...flags] = process.argv;
    const wait = flags.includes('--wait');
    if (flags.includes('--require-absent')) {
        if (wait) {
            throw new Error('--require-absent and --wait cannot be combined');
        }
        await assertUnpublished(version);
        console.log(`Verified ${modulesFor(version).length} POMs and JARs for ${version} are absent from Maven Central.`);
    } else {
        await checkCentral(version, { attempts: wait ? 20 : 1 });
    }
}
