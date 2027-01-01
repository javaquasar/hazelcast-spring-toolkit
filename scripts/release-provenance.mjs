import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { readProjectVersion, resolveReleaseVersion } from './resolve-release-version.mjs';

const SHA = /^[a-f0-9]{40}$/;
const MAIN = 'refs/heads/main';
const integration = 'integration-tests.yml';
const checks = {
    [integration]: ['Run integration tests'],
    'hazelcast-compatibility.yml': [
        'Fenced lock experiment (Community)', 'stage', 'Rehearse final coordinates without signing',
        'Maven starter consumers', 'java-api', 'configuration-metadata', 'boot4-aot',
        'Boot 4 catalog / build A', 'Boot 4 catalog / build B', 'Compare independent Boot 4 catalog builds',
        'Boot 3 tracing / Hazelcast 5.5.0', 'Boot 3 tracing / Hazelcast 5.6.0',
        'Lookup JMH smoke', 'Hazelcast 5.7 baseline', 'compatibility-policy',
        ...[2, 3, 4].flatMap(boot => [
            `Historical upgrade and direct rollback / Boot ${boot}`,
            ...['5.7.0', '5.6.0', '5.5.0'].map(hz => `consumer (${boot}, ${hz})`)
        ])
    ]
};

function command(program, args, label, env = process.env) {
    try {
        return execFileSync(program, args, {
            encoding: 'utf8', env, stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 16 * 1024 * 1024
        }).trim();
    } catch (error) {
        throw new Error(`${label} failed (${error.code ?? error.status ?? 'unknown error'})`);
    }
}

export function runGit(...args) {
    return command('git', args, 'git ' + args[0], { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' });
}

function githubApi(path, paginate) {
    return JSON.parse(command('gh', [
        'api', '--method', 'GET', '-H', 'Accept: application/vnd.github+json',
        '-H', 'X-GitHub-Api-Version: 2022-11-28', ...(paginate ? ['--paginate', '--slurp'] : []), path
    ], 'GitHub API ' + path, { ...process.env, GH_PROMPT_DISABLED: '1' }));
}

export function assertRemoteFirstParent(candidate, git = runGit) {
    if (!SHA.test(candidate)) throw new Error('Candidate must be a full commit SHA');
    const shallow = git('rev-parse', '--is-shallow-repository').trim();
    if (shallow !== 'true' && shallow !== 'false') throw new Error('Cannot determine local Git history depth');
    git('fetch', '--no-tags', '--no-recurse-submodules', '--refmap=',
        ...(shallow === 'true' ? ['--unshallow'] : []), 'origin', MAIN);
    if (shallow === 'true' && git('rev-parse', '--is-shallow-repository').trim() !== 'false') {
        throw new Error('Cannot verify first-parent history from a shallow origin');
    }
    const main = git('rev-parse', '--verify', 'FETCH_HEAD^{commit}').trim();
    if (!SHA.test(main) || !git('rev-list', '--first-parent', main).trim().split(/\r?\n/).includes(candidate)) {
        throw new Error('Candidate is not on the first-parent chain of remote main');
    }
    return main;
}

export function listReleaseRefs(version, historical, git = runGit) {
    const tag = 'refs/tags/v' + version;
    const milestone = 'refs/tags/milestone/' + version;
    return git('ls-remote', 'origin', tag, tag + '^{}',
        ...(historical ? [milestone, milestone + '^{}', 'refs/heads/release/' + version] : []));
}

export function parseRemoteRefs(output) {
    const refs = new Map();
    for (const line of output.trim().split(/\r?\n/).filter(Boolean)) {
        const [id, ref, extra] = line.split('\t');
        if (!SHA.test(id) || !ref?.startsWith('refs/') || extra !== undefined || refs.has(ref)) {
            throw new Error('Invalid or ambiguous remote ref response');
        }
        refs.set(ref, id);
    }
    return refs;
}

export function remoteTag(refs, name) {
    const ref = 'refs/tags/' + name;
    const id = refs.get(ref);
    const peeled = refs.get(ref + '^{}');
    if (!id && peeled) throw new Error('Remote tag is missing its direct ref: ' + ref);
    return { id, commit: peeled ?? id };
}

export function assertReleaseTag(refs, version, candidate, event) {
    const tag = remoteTag(refs, 'v' + version);
    if (event === 'push' && !tag.id) throw new Error('Pushed release tag is missing from origin');
    if (tag.commit && tag.commit !== candidate) throw new Error('Remote release tag points to another commit');
    return tag;
}

const positiveInt = value => Number.isSafeInteger(value) && value > 0;
const sameRepo = (a, b) => typeof a === 'string' && typeof b === 'string' && a.toLowerCase() === b.toLowerCase();
const succeeded = item => item.status === 'completed' && item.conclusion === 'success';

function pagesOf(api, path, key) {
    const pages = api(path, true);
    if (!Array.isArray(pages) || !pages.length
        || pages.some(page => !Array.isArray(key ? page?.[key] : page))) {
        throw new Error('Missing GitHub API evidence: ' + path);
    }
    const items = pages.flatMap(page => key ? page[key] : page);
    if (key && pages.some(page => page.total_count !== items.length)) {
        throw new Error('Incomplete or ambiguous GitHub API evidence: ' + path);
    }
    return items;
}

function mergedPullRequest(api, prefix, repository, candidate) {
    const matches = pr => pr?.merge_commit_sha === candidate && pr.merged_at && pr.base?.ref === 'main'
        && sameRepo(pr.base.repo?.full_name, repository);
    const matchesByCommit = pagesOf(api, `${prefix}/commits/${candidate}/pulls?per_page=100`).filter(matches);
    if (matchesByCommit.length !== 1 || !positiveInt(matchesByCommit[0].number)) {
        throw new Error('Expected exactly one merged PR to this main with the candidate merge SHA');
    }
    const { number } = matchesByCommit[0];
    const pr = api(`${prefix}/pulls/${number}`);
    if (!matches(pr) || pr.merged !== true || pr.number !== number || !SHA.test(pr.head?.sha)
        || !positiveInt(pr.base.repo.id) || !positiveInt(pr.head.repo?.id) || !pr.head.repo.full_name || !pr.head.ref) {
        throw new Error('Missing or inconsistent merged PR details');
    }
    return pr;
}

function workflowEvidence(api, prefix, name, jobNames, pr, repository) {
    const path = '.github/workflows/' + name;
    const pathByHead = `${prefix}/actions/workflows/${name}/runs?event=pull_request&head_sha=${pr.head.sha}&per_page=100`;
    const runs = pagesOf(api, pathByHead, 'workflow_runs').filter(run =>
        run?.event === 'pull_request' && run.head_sha === pr.head.sha
        && sameRepo(run.repository?.full_name, repository) && run.path === path);
    if (runs.length !== 1) throw new Error(`${name}: expected one automatic run for the final PR head`);
    const [run] = runs;
    // GitHub may remove the run's PR links after merge. Never replace a conflicting link.
    if (!Array.isArray(run.pull_requests)) throw new Error(name + ': missing PR association field');
    const links = run.pull_requests.length ? run.pull_requests
        : pagesOf(api, `${prefix}/commits/${pr.head.sha}/pulls?per_page=100`);
    const [link] = links;
    if (links.length !== 1 || link?.number !== pr.number || link.base?.repo?.id !== pr.base.repo.id || link.base.ref !== 'main'
        || link.head?.repo?.id !== pr.head.repo.id || link.head?.sha !== pr.head.sha || link.head.ref !== pr.head.ref
        || !sameRepo(run.head_repository?.full_name, pr.head.repo.full_name) || run.head_branch !== pr.head.ref
        || !succeeded(run) || !positiveInt(run.id) || !positiveInt(run.run_attempt)) {
        throw new Error(`${name}: final PR run is not successful or its association is ambiguous`);
    }
    const jobs = pagesOf(api, `${prefix}/actions/runs/${run.id}/attempts/${run.run_attempt}/jobs?per_page=100`, 'jobs');
    for (const required of jobNames) {
        const matches = jobs.filter(job => job?.name === required);
        const job = matches[0];
        if (matches.length !== 1 || job.run_id !== run.id || job.run_attempt !== run.run_attempt
            || job.head_sha !== pr.head.sha || !succeeded(job)) {
            throw new Error(`${name}: missing or unsuccessful required job: ${required}`);
        }
        if (name === integration) {
            // The automatic PR workflow selects all-tests; require execution, not just a green job shell.
            for (const step of ['Verify the tested revision', 'Run selected suite', 'Retain tracing results',
                'Require executed test kit container case']) {
                const matches = Array.isArray(job.steps) ? job.steps.filter(item => item?.name === step) : [];
                if (matches.length !== 1 || matches[0].conclusion !== 'success') {
                    throw new Error(`${name}: missing or unsuccessful required step: ${step}`);
                }
            }
        }
    }
    const current = api(`${prefix}/actions/runs/${run.id}`);
    if (current?.id !== run.id || current.run_attempt !== run.run_attempt || current.head_sha !== pr.head.sha
        || !succeeded(current)) {
        throw new Error(`${name}: the verified run attempt was superseded`);
    }
    return { path, runId: run.id, attempt: run.run_attempt };
}

export function verifyReleaseProvenance({
    version, projectVersion, repository, event, ref, eventSha, expectedSha, historical
}, { git = runGit, api = githubApi } = {}) {
    if (historical) throw new Error('Historical dispatch requires a separate provenance check');
    if (!/^[\w.-]+\/[\w.-]+$/.test(repository)) throw new Error('Invalid GitHub repository');
    if (event !== 'workflow_dispatch' && event !== 'push') throw new Error('Unsupported release event: ' + event);
    const tag = 'v' + version;
    if (ref !== (event === 'push' ? 'refs/tags/' + tag : MAIN)) throw new Error('Invalid ordinary release ref: ' + ref);
    if (typeof version !== 'string' || resolveReleaseVersion(event, tag, projectVersion) !== version) {
        throw new Error('Release version does not match the final project version');
    }
    if (!SHA.test(eventSha) || (event === 'workflow_dispatch' && expectedSha !== eventSha)) {
        throw new Error('Release event SHA must match the full expected SHA for dispatch');
    }
    const candidate = git('rev-parse', '--verify', 'HEAD').trim();
    if (!SHA.test(candidate) || (event === 'workflow_dispatch' && candidate !== eventSha)) {
        throw new Error('Checkout does not match the release event SHA');
    }
    const liveTag = assertReleaseTag(parseRemoteRefs(listReleaseRefs(version, false, git)), version, candidate, event);
    if (event === 'push' && eventSha !== candidate && eventSha !== liveTag.id) {
        throw new Error('Push event SHA does not match the checkout or the live annotated release tag');
    }
    const main = assertRemoteFirstParent(candidate, git);
    const prefix = 'repos/' + repository;
    const pr = mergedPullRequest(api, prefix, repository, candidate);
    const head = pr.head.sha;
    const tree = git('rev-parse', '--verify', candidate + '^{tree}').trim();
    const commit = api(`${prefix}/git/commits/${head}`);
    if (!SHA.test(tree) || commit?.sha !== head || commit.tree?.sha !== tree) {
        throw new Error('Merged candidate tree and final PR head tree differ or are unavailable');
    }
    const workflows = Object.entries(checks).map(([name, jobs]) => workflowEvidence(api, prefix, name, jobs, pr, repository));
    return {
        version, candidate, event, ref, tag, repository, main,
        pullRequest: { number: pr.number, head, tree }, workflows
    };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const { RELEASE_VERSION, EXPECTED_SHA, GH_TOKEN, GITHUB_REPOSITORY, GITHUB_EVENT_NAME, GITHUB_REF,
        GITHUB_SHA, HISTORICAL_VERSION } = process.env;
    try {
        if (!GH_TOKEN) throw new Error('GH_TOKEN is required to verify release provenance');
        const evidence = verifyReleaseProvenance({
            version: RELEASE_VERSION, projectVersion: readProjectVersion(readFileSync('gradle.properties', 'utf8')),
            repository: GITHUB_REPOSITORY, event: GITHUB_EVENT_NAME, ref: GITHUB_REF, eventSha: GITHUB_SHA,
            expectedSha: EXPECTED_SHA, historical: HISTORICAL_VERSION
        });
        console.log(JSON.stringify(evidence));
    } catch (error) {
        console.error(error.message);
        process.exitCode = 1;
    }
}
