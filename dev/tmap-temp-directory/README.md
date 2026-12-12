# Répertoire des données temporaires du tMap, du tXMLMap et du tUniqRow

Quand un lookup a « Store temp data » activé et que « Chemin du répertoire des données temporaires » est vide, le
Studio écrivait en dur dans le code généré le chemin `<préférence « répertoire par défaut des composants »>/temp`,
c'est-à-dire par défaut le workspace du Studio qui construit le job :

```java
new PersistentSortedLookupManager<row2Struct>(matchingModeEnum_row2,
    "C:/Users/<développeur>/AppData/Workspace/temp" + "/" + jobName + "_tMapData_" + pid + "_Lookup_row2_"
```

Le job dépendait donc du poste qui l'avait construit. Sur un serveur d'exécution, il recréait ce chemin s'il en avait
le droit, et échouait sinon :

```
Exception in component tAdvancedHash_row2
java.io.FileNotFoundException: C:\Users\<développeur>\AppData\Workspace\temp\<JOB>_tMapData_..._KeysData_0.bin (Access is denied)
```

Le tUniqRow avec « Utiliser le disque » reposait sur la même préférence quand son répertoire était vide, mais écrivait
le chemin sans guillemets : le job ne compilait pas (« Le Job est mal configuré »).

## Correction

Champ vide, le code généré lit désormais le répertoire temporaire de la JVM qui exécute le job :

```java
System.getProperty("java.io.tmpdir") + "/" + jobName + "_tMapData_" + pid + "_Lookup_row2_"
```

| Chemin généré | Emplacement |
| --- | --- |
| Fichiers des lookups du tMap | `MapperComponent.getHashConfiguration()` (`org.talend.designer.mapper`) |
| Tri sur disque du flux principal du tMap | `tMap_begin.inc.javajet` (`org.talend.designer.components.localprovider`) |
| Fichiers des lookups du tXMLMap | `XmlMapComponent.getHashConfiguration()` (`org.talend.designer.xmlmap`) |
| Fichiers de tri du tUniqRow sur disque | `tUniqRowOut_begin.javajet` (`org.talend.designer.components.localprovider`) |

Un chemin saisi dans le composant est utilisé tel quel, comme avant. Les jobs déjà construits gardent leur ancien
chemin : il faut les reconstruire.

Le répertoire peut être choisi au lancement avec `-Djava.io.tmpdir=<dossier>`. Le tMap et le tXMLMap le créent s'il
n'existe pas ; le tUniqRow ne crée pas son répertoire.

## Vérification de bout en bout avec le générateur en ligne de commande

`create_test_jobs.py --output <dossier>` produit un projet importable `TMAP_TEMP_DIRECTORY_TEST`. Ses jobs se
contrôlent eux-mêmes : résultat attendu et présence des fichiers temporaires dans `java.io.tmpdir`.

| Job | Contenu |
| --- | --- |
| `TEST_TMAP_TEMP_DIRECTORY` | jointure de deux flux de 1 000 lignes dans un tMap dont le lookup est stocké sur disque, sans répertoire renseigné |
| `TEST_TUNIQROW_TEMP_DIRECTORY` | dédoublonnage de 1 000 lignes dans un tUniqRow sur disque, sans répertoire renseigné |

```sh
python dev/tmap-temp-directory/create_test_jobs.py --output <dossier>
TOS_CLI_GENc -data <workspace> -import --p TMAP_TEMP_DIRECTORY_TEST --f <dossier>/tmap-temp-directory-test-jobs.zip --m \
    -generate --p TMAP_TEMP_DIRECTORY_TEST --process TEST_TMAP_TEMP_DIRECTORY
TOS_CLI_GENc -data <workspace> -generate --p TMAP_TEMP_DIRECTORY_TEST --process TEST_TUNIQROW_TEMP_DIRECTORY
python dev/tmap-temp-directory/run_generated_job.py --workspace <workspace> --libs <dépôt Maven du Studio> --output <dossier vide>
```

`run_generated_job.py` vérifie pour chaque job que :

1. les chemins temporaires du code généré partent de `java.io.tmpdir` (avant la correction, il échoue ici en
   affichant le chemin du workspace) ;
2. le job s'exécute, écrit ses fichiers dans le `java.io.tmpdir` qu'on lui donne et les supprime ;

et, pour le tMap, qu'un `java.io.tmpdir` absent est créé à l'exécution.

Le tXMLMap n'a pas de job de test : sa modification est la même ligne que celle du tMap, vérifiée à la compilation.
