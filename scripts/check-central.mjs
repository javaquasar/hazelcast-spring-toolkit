import { setTimeout as sleep } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';
import { SEMVER_PATTERN } from './validate-release-notes.mjs';

const modules = [
    'core', 'runtime', 'scan-api', 'scan-reflections', 'metrics-spring',
    'spring-common', 'spring-boot2', 'spring-boot3', 'spring-boot4'
];

export async function checkCentral(version, { request = fetch, attempts = 1, delay = sleep, log = console.log } = {}) {
    if (!SEMVER_PATTERN.test(version) || version.includes('SNAPSHOT')) {
        throw new Error('Expected a release version');
    }
    const pending = new Set(modules.flatMap(name => {
        const id = 'hazelcast-toolkit-' + name;
        return ['pom', 'jar'].map(ext => `${id}/${version}/${id}-${version}.${ext}`);
    }));
    for (let attempt = 1; attempt <= attempts; attempt++) {
        for (const path of pending) {
            const url = 'https://repo.maven.apache.org/maven2/io/github/javaquasar/' + path;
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
            log(`Verified ${modules.length} POMs and JARs for ${version} on Maven Central.`);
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
    await checkCentral(process.argv[2], { attempts: process.argv.includes('--wait') ? 20 : 1 });
}
