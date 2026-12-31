#!/usr/bin/env bash
# CI（.github/workflows/ci.yml）と同じ一式を手元で流す。GitHub Actions が動かないとき（無料枠を使い切ったときなど）の、マージの前の全体の確認の予備。
# Git Bash から ./scripts/ci-local.sh で流す。Docker が要る（Testcontainers の MySQL と gitleaks）。
# CI は、同じコードで通っていれば build・全テストと PIT を飛ばす。ここでは、いつも全部流す。
# 最後に、PR の本文に貼れる形で結果を出す。
set -u

cd "$(dirname "$0")/.."

# 結果に載せるコミット。流している間に変わっていないかを最後に確かめる。
# git が失敗すると以降の判定が空の出力で素通りするので、最初に読めることを確かめて止める
start=$(git rev-parse --verify HEAD) || { echo "git でコミットを読めません（所有者の違うフォルダなど）。" >&2; exit 1; }

# 結果がどのコミットのものかを言えるように、手元の変更が無いときだけ流す
status=$(git status --porcelain) || { echo "git status に失敗しました。" >&2; exit 1; }
if [ -n "$status" ]; then
	echo "コミットしていない変更があります。コミットしてから流してください。" >&2
	git status --short >&2
	exit 1
fi

# git worktree の作業ツリーは .git が Windows のパスを指し、gitleaks のコンテナの中の git が読めない。
# 時間のかかる build と PIT を流した後で気づかないように、最初に止める
git_dir=$(git rev-parse --git-dir) || exit 1
git_common_dir=$(git rev-parse --git-common-dir) || exit 1
if [ "$git_dir" != "$git_common_dir" ]; then
	echo "git worktree の作業ツリーです。本体の作業ツリーから流してください。" >&2
	exit 1
fi

# 公式の gitleaks のイメージ（v8.30.1）。タグでなくダイジェストで固定する
GITLEAKS_IMAGE=ghcr.io/gitleaks/gitleaks@sha256:c00b6bd0aeb3071cbcb79009cb16a60dd9e0a7c60e2be9ab65d25e6bc8abbb7f

results=()
failed=0

run() {
	local name=$1
	shift
	echo "==> ${name}"
	if "$@"; then
		results+=("  - ${name}: 通った")
	else
		results+=("  - ${name}: **落ちた**")
		failed=1
	fi
}

# gitleaks は、コンテナの中で git が失敗しても「0 commits scanned」で終了コード 0 を返す。
# 終了コードだけでは「通った」と区別できないので、走査したコミットが 1 件以上あることも見る。
scan_secrets() {
	local out code esc
	# Git Bash がパスを Windows 向けに書き換えないようにする。見つけた値はログに出さない（--redact）
	out=$(env MSYS_NO_PATHCONV=1 docker run --rm -v "$(pwd -W 2>/dev/null || pwd):/repo" "$GITLEAKS_IMAGE" git /repo --redact --verbose 2>&1)
	code=$?
	printf '%s\n' "$out"
	if [ "$code" -ne 0 ]; then
		return "$code"
	fi
	# 出力の色の制御文字を取り除いてから数える
	esc=$(printf '\033')
	if ! printf '%s\n' "$out" | sed "s/${esc}\[[0-9;]*m//g" | grep -Eq '[1-9][0-9]* commits scanned'; then
		echo "走査したコミットが 0 件でした（Docker から見えないフォルダなどでは走査できません）。" >&2
		return 1
	fi
	return 0
}

run "build・全テスト（./gradlew build）" ./gradlew build
# build が落ちたら、時間のかかる PIT は流さない（CI でも、build の手順が落ちたら PIT の手順は流れない）。走査は、結果をまとめて PR に貼るため、いつも流す
if [ "$failed" -eq 0 ]; then
	run "PIT（./gradlew pitest）" ./gradlew pitest
else
	results+=("  - PIT（./gradlew pitest）: 飛ばした（build が落ちたため）")
fi
run "秘密情報の走査（gitleaks、全部の履歴）" scan_secrets

# 流している間にコミットや作業ツリーが変わっていたら、結果は start のコミットのものと言えない。git で確かめられないときも同じに扱う
if ! end_status=$(git status --porcelain) || [ -n "$end_status" ] || [ "$(git rev-parse HEAD)" != "$start" ]; then
	results+=("  - 作業ツリー: **実行中に変わった（または確かめられなかった）**")
	failed=1
fi

echo
echo "- 全体の確認の結果（手元、$(date '+%Y-%m-%d')、最後のコミット: $(git rev-parse --short "$start")）:"
printf '%s\n' "${results[@]}"
exit "$failed"
