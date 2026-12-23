## Summary / 变更摘要

<!-- Briefly explain what changed and why. -->

## Type of Change / 变更类型

- [ ] Bug fix (`fix`)
- [ ] New feature (`feat`)
- [ ] Security / hardening (`security`)
- [ ] Refactor / cleanup (`refactor`)
- [ ] Documentation (`docs`)
- [ ] CI / build / release (`chore`)

## Checklist / 提交前检查

- [ ] No hardcoded secrets, API keys, tokens, private IPs, or personal data added
- [ ] Relevant unit tests added or updated
- [ ] `python3 -m unittest discover -s hub-accounts/tests` passes (if backend touched)
- [ ] `python3 -m unittest discover -s scripts/tests` passes (if scripts touched)
- [ ] `verify_migrations.py` & `selftest_verify_migrations.py` pass (if Room schema touched)
- [ ] `cd LiukoushuiHub && ./gradlew testDebugUnitTest --no-daemon` passes (if Android touched)
