# Code signing policy

## Spring Transaction Analyzer

The Windows installer in [desktop-1.0.0](https://github.com/mazy06/spring-transaction-analyzer/releases/tag/desktop-1.0.0) has no publisher signature. This project is seeking admission to the free SignPath Foundation program. No approval or endorsement is implied. macOS packages are outside this policy.

The following credit applies only to releases explicitly marked as signed after approval.

> Free code signing provided by [SignPath.io](https://signpath.io/), certificate by [SignPath Foundation](https://signpath.org/)

## Responsibilities

- Author and reviewer of external changes — [Toufik Mazy (@mazy06)](https://github.com/mazy06)
- Signing approver — [Toufik Mazy (@mazy06)](https://github.com/mazy06)

Maintainers must use multi-factor authentication on GitHub and SignPath. External changes require review before merging. The approver reviews the commit, build and installer for each signing request. A submission does not constitute approval.

## Verification

The [Windows workflow](.github/workflows/windows-signing.yml) builds from this repository's main branch on GitHub-hosted runners. It requests a signature only for the Windows installer built in that run. It does not ask SignPath to sign third-party binaries separately. The signed file is accepted only with a valid, timestamped Authenticode signature from SignPath Foundation.

To verify a signed release, open the installer properties in Windows, select Digital Signatures and check the publisher and signature status. Use Settings → Apps → Installed apps to uninstall Spring Transaction Analyzer.

## Privacy

The application processes the files or text you select locally. It does not collect usage analytics or send your input to the maintainer. It will not transfer information to other networked systems unless specifically requested by the person installing or operating it. Generated HTML reports may contain project details. Review them before sharing.

## Maintainer setup

After acceptance, link this repository to the GitHub.com trusted build system in SignPath. Use the [installer configuration](.github/signpath/installer.xml) with a release policy requiring human approval. Limit builds to this repository, the main branch and the Windows signing workflow.

1. Store the SignPath submitter credential as the GitHub Actions secret `SIGNPATH_API_TOKEN`. Use a submitter without approval rights.
2. Set repository variable `SIGNPATH_SIGNING_POLICY_SLUG` to the assigned release policy. Set `SIGNPATH_PROJECT_SLUG` if it differs from `spring-transaction-analyzer` and `SIGNPATH_ARTIFACT_CONFIGURATION_SLUG` if the installer configuration is not the default.
3. Set `SIGNPATH_ORGANIZATION_ID` last to enable submission. Without it, the workflow only builds and tests the installer.
4. Run **Windows installer and SignPath** on main, or push a reviewed change to main. Approve the request in SignPath after review. The workflow waits up to 105 minutes and retains the verified EXE for seven days. It does not overwrite existing releases. Review the signed installer and update the release checksums before publishing.
