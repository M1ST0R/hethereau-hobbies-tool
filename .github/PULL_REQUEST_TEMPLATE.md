## Summary

Describe the change and why it is needed.

## Scope

- [ ] One logical fix or feature
- [ ] No unrelated gameplay timing, coordinates or OCR threshold changes
- [ ] README / docs updated when user-visible behavior changes
- [ ] Regression test added or reason explained

## Verification

- [ ] `py_compile`
- [ ] `unittest`
- [ ] `pyflakes`
- [ ] Ruff
- [ ] Mypy (non-blocking baseline)
- [ ] QML smoke test
- [ ] Android unit test / build, when relevant

List exact commands and results. Mark Windows device, Android device, and real-game checks that were not run as requiring manual verification.

## Safety and privacy

- [ ] No real gameplay screenshots or personal data committed
- [ ] No credentials, signing keys, tokens or local configuration committed
- [ ] Automated tests do not send input to a live game
