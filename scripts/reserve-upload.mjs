import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { assertUnpublished } from './check-central.mjs';

export async function reserveUpload(version, commit, { bundle, sha256, request, refs, create, historical, source }) {
    if (!bundle?.length || createHash('sha256').update(bundle).digest('hex') !== sha256) {
        throw new Error('Downloaded Central bundle does not match the verified SHA-256');
    }
    await assertUnpublished(version, { request });
    const remote = new Map(refs().trim().split('\n').filter(Boolean).map(line => {
        const [id, ref] = line.trim().split('\t');
        return [ref, id];
    }));
    const tag = name => remote.get('refs/tags/' + name + '^{}') ?? remote.get('refs/tags/' + name);
    const release = tag('v' + version);
    if (release && release !== commit) throw new Error('Remote release tag points to another commit');
    if (historical && (!source || tag('milestone/' + version) !== source
        || remote.get('refs/heads/release/' + version) !== commit)) {
        throw new Error('Remote historical refs changed since validation');
    }
    // Atomically create, never update. A previous POST can still be pending despite public 404s.
    create('refs/tags/central-upload/' + version, commit);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const { RELEASE_VERSION, BUILD_COMMIT, SOURCE_COMMIT, HISTORICAL_VERSION, GITHUB_REPOSITORY } = process.env;
    await reserveUpload(RELEASE_VERSION, BUILD_COMMIT, {
        bundle: readFileSync(`build/central-bundles/hazelcast-toolkit-${RELEASE_VERSION}-central-bundle.zip`),
        sha256: process.env.BUNDLE_SHA256,
        source: SOURCE_COMMIT,
        historical: Boolean(HISTORICAL_VERSION),
        refs: () => execFileSync('git', ['ls-remote', 'origin', 'refs/tags/*', 'refs/heads/release/*'], { encoding: 'utf8' }),
        create: (ref, sha) => execFileSync('gh', [
            'api', '--method', 'POST', 'repos/' + GITHUB_REPOSITORY + '/git/refs',
            '-f', 'ref=' + ref, '-f', 'sha=' + sha
        ])
    });
}
