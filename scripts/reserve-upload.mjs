import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { assertUnpublished } from './check-central.mjs';
import {
    assertReleaseTag, assertRemoteFirstParent, listReleaseRefs, parseRemoteRefs, remoteTag
} from './release-provenance.mjs';

export async function reserveUpload(version, commit, {
    bundle, sha256, request, create, historical, source, event,
    refs = () => listReleaseRefs(version, historical), checkMain = assertRemoteFirstParent
}) {
    if (!bundle?.length || createHash('sha256').update(bundle).digest('hex') !== sha256) {
        throw new Error('Downloaded Central bundle does not match the verified SHA-256');
    }
    if (event !== 'workflow_dispatch' && (event !== 'push' || historical)) {
        throw new Error('Unsupported reservation event: ' + event);
    }
    await assertUnpublished(version, { request });
    if (historical && !source) throw new Error('Remote historical refs changed since validation');
    checkMain(historical ? source : commit);
    const remote = parseRemoteRefs(refs());
    assertReleaseTag(remote, version, commit, event);
    if (historical && (remoteTag(remote, 'milestone/' + version).commit !== source
        || remote.get('refs/heads/release/' + version) !== commit)) {
        throw new Error('Remote historical refs changed since validation');
    }
    // Atomically create, never update. A previous POST can still be pending despite public 404s.
    create('refs/tags/central-upload/' + version, commit);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const {
        RELEASE_VERSION, BUILD_COMMIT, SOURCE_COMMIT, HISTORICAL_VERSION, GITHUB_REPOSITORY, GITHUB_EVENT_NAME
    } = process.env;
    await reserveUpload(RELEASE_VERSION, BUILD_COMMIT, {
        bundle: readFileSync(`build/central-bundles/hazelcast-toolkit-${RELEASE_VERSION}-central-bundle.zip`),
        sha256: process.env.BUNDLE_SHA256,
        source: SOURCE_COMMIT,
        historical: Boolean(HISTORICAL_VERSION),
        event: GITHUB_EVENT_NAME,
        create: (ref, sha) => execFileSync('gh', [
            'api', '--method', 'POST', 'repos/' + GITHUB_REPOSITORY + '/git/refs',
            '-f', 'ref=' + ref, '-f', 'sha=' + sha
        ])
    });
}
