#!/usr/bin/env bash
# Run from the isolated build directory with a JDK on PATH and no external network.
set -euo pipefail

compiler=${1:-native-image}
if [[ "$compiler" = docker ]]; then
    compiler=(docker run --rm --network none --memory=7g --cpus=3
        --user "$(id -u):$(id -g)" -v "$PWD:/work" -w /work
        ghcr.io/graalvm/native-image-community@sha256:0d936f32bb8acb5bc60c41b33e05f064d7a6aaf36b726538296c54949bd4a3c0)
else
    compiler=("$compiler")
fi
if [[ "$compiler" != checks ]]; then "${compiler[@]}" --version; fi
java -version
verify() {
    if [[ -n $(find control image -type l -print -quit) ]]; then
        echo "Symlink in compiler inputs" >&2
        return 1
    fi
    sha256sum --quiet -c inputs.sha256 || return 1
    diff -u <(cut -c67- inputs.sha256 | sort) <(find control image -type f | sort)
}
compile() {
    local output=$1 class=$2 cp=$3
    verify
    timeout 15m "${compiler[@]}" --no-fallback -J-Xmx5g --parallelism=3 -cp "$cp" -o "$output" "$class"
    stat -c '%n %s bytes' "$output"
}
run_pair() {
    timeout 120s java -cp 'image:./image/lib/*' probe.Harness "$1" "$2"
}

verify
scratch=$(mktemp -d)
mkdir -p "$scratch/control" "$scratch/image/lib"
(
    cd "$scratch"
    printf 'original' > image/lib/check.jar
    sha256sum image/lib/check.jar > inputs.sha256
    verify
    printf 'changed' > image/lib/check.jar
    if verify >/dev/null 2>&1; then exit 1; fi
    printf 'original' > image/lib/check.jar
    ln -s check.jar image/lib/extra.jar
    if verify >/dev/null 2>&1; then exit 1; fi
)
# Terminate the owning JVM immediately after it launches a stalled child.
java -cp 'image:./image/lib/*' probe.Harness aot stalled > "$scratch/parent.log" 2>&1 &
parent=$!
for _ in {1..300}; do
    child=$(pgrep -P "$parent" -x java || true)
    if [[ -n "$child" ]]; then break; fi
    sleep 0.1
done
kill -TERM "$parent"
wait "$parent" || [[ $? == 143 ]]
[[ -n "$child" ]]
if kill -0 "$child" 2>/dev/null; then
    echo "Child survived cancellation" >&2
    exit 1
fi
echo "CANCELLATION_OK"
if [[ "$compiler" = checks ]]; then exit 0; fi
compile hello probe.Hello control
timeout 15s ./hello
compile plain probe.Plain 'control:control/lib/*'
run_pair plain ./plain
compile client probe.ClientApp 'image:image/lib/*'
for attempt in 1 2; do
    run_pair native ./client | tee "native-$attempt.log"
done
[[ $(grep -h '^ENDPOINT=' native-{1,2}.log | sort -u | wc -l) == 2 ]]
