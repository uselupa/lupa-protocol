<p align="center">
  <a href="https://github.com/uselupa/lupa">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/uselupa/lupa/main/docs/brand/lupa-wordmark-dark.svg">
      <img alt="Lupa" src="https://raw.githubusercontent.com/uselupa/lupa/main/docs/brand/lupa-wordmark-light.svg" height="56">
    </picture>
  </a>
</p>

<h1 align="center">Lupa — protocol</h1>

<p align="center">
  <a href="https://github.com/uselupa/lupa-protocol/actions/workflows/cicd.yml"><img alt="CI/CD" src="https://github.com/uselupa/lupa-protocol/actions/workflows/cicd.yml/badge.svg?event=push"></a>
  <a href="LICENSE"><img alt="License: Apache 2.0" src="https://img.shields.io/badge/license-Apache%202.0-FF6B4A?style=flat-square"></a>
  <a href="https://github.com/uselupa/lupa-protocol/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/uselupa/lupa-protocol?style=flat-square&color=1C0F23&label=release"></a>
  <a href="https://github.com/uselupa/lupa"><img alt="Part of Lupa" src="https://img.shields.io/badge/part%20of-Lupa-FFC857?style=flat-square"></a>
</p>

<p align="center"><i>Part of <a href="https://github.com/uselupa/lupa"><b>Lupa</b></a> — watch any line of a running program. No redeploy. No restart.</i></p>

---

The language-neutral description of Lupa probes, events and HTTP interfaces ([PROTOCOL.md](PROTOCOL.md)), and its Java implementation: the JSON reader and writer shared by the Java agent and the server, with no dependencies. Maven coordinates: `dev.lupa:lupa-protocol:0.42.0`.

Build and test:

    mvn -B verify

Install into the local Maven repository (the other Java Lupa repositories need this first):

    mvn -B install

Part of [Lupa](https://github.com/uselupa/lupa).

---

<p align="center">
  <a href="https://github.com/uselupa/lupa">Lupa</a> ·
  <a href="https://github.com/uselupa/.github/blob/main/CONTRIBUTING.md">Contributing</a> ·
  <a href="https://github.com/uselupa/.github/blob/main/SECURITY.md">Security</a> ·
  <a href="https://github.com/uselupa/.github/blob/main/CODE_OF_CONDUCT.md">Code of conduct</a> ·
  <a href="LICENSE">Apache 2.0</a>
</p>
