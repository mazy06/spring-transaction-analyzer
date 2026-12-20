<div align="center">

<img src="docs/icon.svg" alt="" width="96">

# Spring Transaction Analyzer

**Montre ce que Spring fait vraiment de chaque @Transactional : celles qui sont ignorées, les erreurs qui n'annulent rien, et les appels qui bloquent la base.**

[Installation](#installation) · [Utilisation](#utilisation) · [Règles](#règles) · [Limites](#limites)

[![build](https://github.com/mazy06/spring-transaction-analyzer/actions/workflows/build.yml/badge.svg)](https://github.com/mazy06/spring-transaction-analyzer/actions/workflows/build.yml)
[![version](https://img.shields.io/github/v/release/mazy06/spring-transaction-analyzer?label=version)](https://github.com/mazy06/spring-transaction-analyzer/releases/latest)
![Java 17+](https://img.shields.io/badge/Java-17%2B-orange)
![Spring](https://img.shields.io/badge/Spring-6DB33F?logo=spring&logoColor=white)
[![Licence MIT](https://img.shields.io/badge/licence-MIT-lightgrey)](LICENSE)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/apercu-sombre.png">
  <img src="docs/apercu-clair.png" alt="Vue d'ensemble : carte des transactions par classe, avec les problèmes en rouge" width="850">
</picture>

[Application de bureau](https://github.com/mazy06/spring-transaction-analyzer/releases/tag/desktop-1.0.0) · [Code signing policy](CODE_SIGNING.md)

</div>

## Pourquoi

`@Transactional` a l'air simple, mais elle ne fonctionne pas toujours comme on le croit. Elle est ignorée quand un objet appelle sa propre méthode, une `IOException` n'annule rien, et un appel HTTP au mauvais endroit peut occuper toutes les connexions à la base.

Rien de tout cela ne provoque d'erreur à la compilation. L'outil lit ton code source, suit les appels de méthode en méthode, et te montre chaque cas avec un schéma. Il ne lance pas l'application et ne se connecte à aucune base.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/probleme-sombre.png">
  <img src="docs/probleme-clair.png" alt="Un problème expliqué : le schéma montre un appel HTTP au milieu de la transaction" width="850">
</picture>

## Installation

Il faut Java 17 ou plus. Télécharge `spring-transaction-analyzer.jar` depuis la [dernière version](https://github.com/mazy06/spring-transaction-analyzer/releases/latest), ou en ligne de commande :

```bash
curl -LO https://github.com/mazy06/spring-transaction-analyzer/releases/latest/download/spring-transaction-analyzer.jar
```

Ce fichier fonctionne seul, sur macOS, Windows et Linux.

## Utilisation

```bash
java -jar spring-transaction-analyzer.jar ~/mon-projet --format html --output rapport.html
```

Ouvre ensuite `rapport.html`. Pour essayer tout de suite, le dossier `examples` de ce dépôt contient une boutique volontairement fautive.

| Option | Effet |
|---|---|
| `--format F` | `text` (par défaut), `html`, `json` ou `github` |
| `--output FICHIER` | Écrit le rapport dans un fichier |
| `--since REF` | N'affiche que les fichiers modifiés depuis une branche ou un commit Git |
| `--fail-on N` | Code de sortie 1 à partir de `high` (par défaut), `medium`, `low`, ou `never` |
| `--ignore REGLES` | Règles à ignorer, séparées par des virgules |

### Dans GitHub Actions

Avec `--format github`, les problèmes apparaissent directement sur les lignes de la pull request.

```yaml
- uses: actions/checkout@v4
  with:
    fetch-depth: 0
- run: curl -sSLO https://github.com/mazy06/spring-transaction-analyzer/releases/latest/download/spring-transaction-analyzer.jar
- run: java -jar spring-transaction-analyzer.jar . --since origin/main --format github
```

### Ignorer une règle

Ajoute un commentaire dans la méthode, ou juste au-dessus :

```java
// tx-ignore TX007 : l'appel répond toujours en moins de 50 ms
@Transactional
public void pay(Order order) { … }
```

## Règles

| Règle | Niveau | Problème |
|---|---|---|
| TX001 | Faible à élevé | Appel interne : `@Transactional` est ignorée |
| TX002 | Moyen ou élevé | Appel interne : `REQUIRES_NEW` ou une autre propagation est ignorée |
| TX003 | Élevé | Annotation sur une méthode privée, statique, finale ou `@PostConstruct` |
| TX004 | Moyen ou élevé | Exception vérifiée (`IOException`…) qui n'annule pas la transaction |
| TX005 | Moyen ou élevé | Exception attrapée alors que la transaction est déjà condamnée |
| TX006 | Moyen | Exception attrapée : un travail incomplet est validé |
| TX007 | Moyen ou élevé | Appel HTTP, e-mail, message ou fichier distant pendant une transaction |
| TX008 | Moyen | Autre thread lancé avant la validation des données |
| TX009 | Élevé | Écriture perdue dans un `@TransactionalEventListener` |
| TX010 | Élevé | Écriture dans une transaction en lecture seule |
| TX011 | Élevé | Requête `@Modifying` ou `deleteBy…` appelée sans transaction |
| TX012 | Moyen | Plusieurs écritures sans transaction commune |

## Limites

- L'outil lit le code, il ne l'exécute pas. Une écriture placée derrière une condition jamais vraie peut donner une fausse alerte.
- Les appels sont suivis sur six niveaux. Ceux faits par réflexion ou par une librairie externe ne sont pas vus.
- Les transactions déclarées en XML ou par un aspect AspectJ ne sont pas reconnues.
- Les bases non relationnelles (MongoDB, Redis…) et les transactions réactives ne sont pas analysées.
- Seul le code Java est lu, pas Kotlin.

## Développement

```bash
mvn package
```

Le résultat est `target/spring-transaction-analyzer.jar`.

## Licence

[MIT](LICENSE)
