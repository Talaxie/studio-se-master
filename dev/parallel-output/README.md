# Exécution parallèle des composants de sortie (« Activer l'exécution parallèle »)

Reprise dans Talaxie de l'option des paramètres avancés des composants de sortie base de données, visible dans le
designer par la pastille « x2 ». Elle existait dans les éditions payantes de Talend ; dans la base open source, l'option
était conservée dans les jobs importés mais ignorée sans avertissement, et le job s'exécutait en séquentiel.

Composants concernés : les 25 sorties dont l'en-tête déclare `PARALLELIZE="true"` (tMSSqlOutput, tOracleOutput,
tMysqlOutput, tPostgresqlOutput, tDB2Output, tSybaseOutput, tTeradataOutput, tHSQLDbOutput, tSQLiteOutput…).
Aucun job client n'est modifié : un job qui portait déjà l'option la retrouve active.

## Ce qui manquait

Les gabarits de génération (`subprocess_header.javajet`, `subprocess_footer.javajet`, `header.javajet`, les gabarits
des 25 sorties) et `DataProcess.checkUseParallelize()` étaient déjà présents. Il manquait :

| Élément | Emplacement |
| --- | --- |
| Composants techniques `tAsyncOut` et `tAsyncIn` | `tdi-studio-se/.../org.talend.designer.components.localprovider/components/` |
| Classes d'exécution `ParallelThread` et `ParallelThreadPool` | `tcommon-studio-se/.../org.talend.librariesmanager/resources/java/routines/system/` |
| Paramètres et affichage, réservés à l'édition équipe | `EmfComponent`, `JobSettingsManager`, `NodeContainerFigure`, `TalendEditorContextMenuProvider` |

Ces éléments sont écrits pour Talaxie à partir du contrat imposé par les gabarits open source ; aucun code des
composants propriétaires d'origine n'est repris.

## Fonctionnement

À la génération, `DataProcess` coupe le flux devant le composant parallélisé `<nom>` :

- `tAsyncOut_<nom>` termine le flux principal. Il copie chaque ligne dans un tampon ; quand le tampon atteint la
  « taille de l'unité de parallélisation » du job (onglet Extra, 25 000 par défaut), il le confie à un thread.
- `tAsyncIn_<nom>` démarre le sous-job exécuté par chaque thread : le composant de sortie y ouvre sa propre connexion,
  traite les tampons reçus, puis se termine quand le flux n'a plus de lignes.

Le nombre de threads est le « nombre d'exécutions parallèles » du composant (2 par défaut). Le flux principal attend
quand tous les threads sont occupés : la mémoire reste bornée à un tampon par thread, plus celui en cours de
remplissage. Comme dans Talend, la taille de lot et l'intervalle de commit du composant deviennent la taille du
tampon : chaque tampon est écrit et validé avant que le thread n'en demande un autre.

Erreurs : la première erreur arrête le pool. Les autres threads cessent d'écrire à la ligne suivante, le flux principal
échoue avec l'erreur du composant (`Exception in component <nom>`), et les liens OnComponentError / OnSubjobError du
sous-job d'origine s'exécutent comme en séquentiel. Si c'est le flux principal qui échoue, les threads sont arrêtés et
attendus 30 secondes au plus.

Variables globales : chaque thread travaille sur sa propre copie de la `globalMap` ; ses écritures sont reportées dans
celle du job à la fin. Les compteurs `<nom>_NB_LINE*` sont la somme des threads, pour l'exécution en cours.

## Limites

- Les lignes ne sont plus écrites dans l'ordre du flux : deux mises à jour de la même clé placées dans des tampons
  différents peuvent s'appliquer dans le désordre.
- Avec « Utiliser une connexion existante », tous les threads partagent la même connexion : le job fonctionne, mais
  sans gain. Le parallélisme réel demande une connexion par thread, donc les paramètres de connexion du composant.
- Un lien OnComponentOk partant du composant parallélisé s'exécute dans chaque thread, donc une fois par thread
  (comportement des gabarits existants).
- Sans ligne en entrée, le composant ne s'exécute pas ; ses compteurs sont alors absents de la `globalMap`.
- Les actions sur la table sont ignorées en mode parallèle (déjà le cas dans les gabarits : paramètre masqué).
- Les composants génériques (TCOMP) restent hors périmètre : leur paramètre est toujours conditionné à l'édition équipe.
- `components.cache` est produit par le build Maven : dans un Studio déjà construit, de nouveaux composants ne sont
  vus qu'après régénération de cet index (`-Dgenerate.component.cache=true`).

Si les deux composants techniques sont introuvables, `DataProcess` journalise le fait et génère le code séquentiel,
au lieu d'un job qui ne compile pas.

## Tests reproductibles

Prérequis : Python 3, JDK 21, JUnit 4.13.2 dans le dépôt Maven local, un dossier `plugins` de Talaxie utilisé en
lecture seule. Depuis la racine du monodépôt :

```sh
python dev/parallel-output/run_tests.py --plugins /chemin/vers/Talaxie/plugins --output /tmp/parallel-output-tests
```

Le script :

1. compile `ParallelThread` / `ParallelThreadPool` en Java 8 et lance `ParallelThreadPoolTest` (8 tests : répartition
   des tampons, attente du flux principal, isolement et fusion des `globalMap`, erreur d'un thread, `Error` non
   capturée, échec du flux principal, tampon vide, interruption) ;
2. compile les six émetteurs JET réels de `tAsyncOut` et `tAsyncIn` ;
3. émet leur code pour trois variantes (défaut, exécution sans ligne, log4j), l'insère dans l'ossature d'un job et
   l'exécute : chaque ligne écrite une fois, un commit par tampon, compteurs, copie des colonnes Dynamic, erreur dans
   un thread, erreur du flux principal.

## Vérification de bout en bout avec le générateur en ligne de commande

`create_test_jobs.py --output <dossier>` produit un projet importable `PARALLEL_OUTPUT_TEST`. Ses jobs n'utilisent
qu'une base HSQLDB en mémoire :

| Job | Attendu |
| --- | --- |
| `TEST_PARALLEL_OUTPUT` | 10 500 lignes insérées par 3 threads puis mises à jour par 2 ; le job se contrôle lui-même et affiche `PARALLEL OUTPUT TEST OK` |
| `TEST_PARALLEL_OUTPUT_FAILURE` | clé dupliquée dans un thread : le job échoue |
| `TEST_PARALLEL_OUTPUT_HANDLED` | même erreur avec un lien OnSubjobError : la branche d'erreur s'exécute et lit le message |
| `TEST_SEQUENTIAL_HANDLED` | témoin séquentiel du précédent, pour comparer le code de retour |

Des déclencheurs enregistrent la session de base qui écrit chaque ligne : le premier job vérifie ainsi que 3 puis 2
connexions distinctes ont réellement travaillé.

```sh
TOS_CLI_GENc -data <workspace> -import --p PARALLEL_OUTPUT_TEST --f <dossier>/parallel-output-test-jobs.zip
TOS_CLI_GENc -data <workspace> -generate --p PARALLEL_OUTPUT_TEST --process TEST_PARALLEL_OUTPUT
python dev/parallel-output/run_generated_jobs.py --workspace <workspace> --libs <dossiers de bibliothèques>
```

La génération exige que les bibliothèques des jobs (HSQLDB, log4j…) soient déjà installées dans le Studio ; sinon elle
demande l'acceptation de leurs licences, ou échoue avec « Jars manquants ». Les mêmes jobs peuvent être importés et
lancés avec le bouton Exécuter du Studio.
