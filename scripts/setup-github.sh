#!/usr/bin/env bash
# Run from an authenticated maintainer machine. This script never reads secret values.
set -euo pipefail
repo='AQSAMA/FAndroidTerminal'
if (($# == 1)); then repo=$1; fi
if (($# > 1)) || [[ ! $repo =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]] ||
  [[ $repo =~ (^|/)\.\.?(/|$) ]]; then
  printf '%s\n' 'Usage: scripts/setup-github.sh [owner/repository]' >&2
  exit 2
fi
command -v gh >/dev/null || { echo 'Install GitHub CLI and run gh auth login first.' >&2; exit 1; }
gh auth status
[[ $(gh api "repos/$repo" --jq '.permissions.admin') == true ]] || { echo 'Repository administration permission required.' >&2; exit 1; }

put_json() {
  printf '%s' "$2" | gh api --method PUT "repos/$repo/$1" --input - >/dev/null
}

configure_channel() {
  local channel=$1 endpoint policies
  endpoint="environments/$channel"
  put_json "$endpoint" '{"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}'
  # Do not mistake an API/transient failure for a missing branch policy.
  policies=$(gh api "repos/$repo/$endpoint/deployment-branch-policies" --paginate --jq '.branch_policies[].name')
  if ! grep -qx main <<<"$policies"; then
    printf '%s' '{"name":"main","type":"branch"}' |
      gh api --method POST "repos/$repo/$endpoint/deployment-branch-policies" --input - >/dev/null
  fi
}

gh api --method PATCH "repos/$repo" -F allow_squash_merge=true -F allow_merge_commit=false -F allow_rebase_merge=false -F delete_branch_on_merge=true >/dev/null
put_json 'actions/permissions/workflow' '{"default_workflow_permissions":"read","can_approve_pull_request_reviews":false}'
configure_channel preview
configure_channel production
put_json 'branches/main/protection' '{"required_status_checks":{"strict":true,"contexts":["Foundation","Android build and checks"]},"enforce_admins":true,"required_pull_request_reviews":{"dismiss_stale_reviews":true,"required_approving_review_count":0},"restrictions":null,"required_conversation_resolution":true,"allow_force_pushes":false,"allow_deletions":false}'
gh variable set PREVIEW_ENABLED --repo "$repo" --body true
printf '%s\n' 'Repository policies configured. Set distinct signing identities with scripts/setup-signing.py.'
