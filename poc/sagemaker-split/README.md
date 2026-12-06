# SageMaker split: a proof of concept

A packaging proof of concept for [aws/aws-sdk-java-v2#5687](https://github.com/aws/aws-sdk-java-v2/issues/5687) (the
SageMaker module is too large for AWS Lambda). It repackages the **published** `software.amazon.awssdk:sagemaker:2.44.10`
from Maven Central into smaller jars without changing a single class: every class keeps its package and its bytes. It
is a standalone Maven project, not part of the SDK's build, and doesn't touch the code generator.

## The jars

The class lists come from a bytecode analysis of the published jar: each operation's closure (its request, response,
marshaller, paginators and every class they reach), 397 operations grouped into 64 families by the resource they act on
(`CreateTrainingJob`, `ListTrainingJobs` → `Training`), a family's exclusive classes in its own jar, classes several
families share in the core. Families that mostly reach other families' shapes (`Search` and a few small ones) depend on
those families' jars instead of making the shapes shared. The asynchronous client and its paginators' publishers form a
jar of their own.

One more jar came from running the result: **`sagemaker-requests`** holds every operation's top-level request and request
marshaller. The first build of this PoC left them in their families and building the client failed with
`NoClassDefFoundError: .../model/SearchRequest` in `DefaultSageMakerClientBuilder.buildClient`: when the JVM links
`DefaultSageMakerClient`, the verifier loads each request and marshaller class to check it against `SdkRequest` and
`Marshaller`. They have to be on the classpath; their nested builders and the shapes they reach don't.

| Jar | Compressed MB | Extracted MB | Classes |
| --- | ---: | ---: | ---: |
| `sagemaker-2.44.10.jar` (published) | 15.3 | 47.8 | 8073 |
| `sagemaker-requests` | 2.5 | 7.7 | 793 |
| `sagemaker-core` | 1.3 | 4.6 | 630 |
| `sagemaker-family-model` | 1.0 | 3.2 | 606 |
| `sagemaker-async` | 0.6 | 3.0 | 294 |
| `sagemaker-family-cluster` | 0.8 | 2.4 | 431 |
| `sagemaker-family-inference` | 0.7 | 2.1 | 394 |
| `sagemaker-family-training` | 0.6 | 2.0 | 346 |
| `sagemaker-family-search` | 0.5 | 1.7 | 173 |
| `sagemaker-family-pipeline` | 0.5 | 1.5 | 308 |
| `sagemaker-family-auto` | 0.5 | 1.4 | 243 |
| `sagemaker-family-endpoint` | 0.5 | 1.4 | 245 |
| `sagemaker-family-ai` | 0.4 | 1.3 | 255 |
| `sagemaker-family-monitoring` | 0.3 | 0.8 | 157 |
| `sagemaker-family-hub` | 0.2 | 0.7 | 144 |
| `sagemaker-family-feature` | 0.2 | 0.7 | 138 |
| `sagemaker-family-trial` | 0.2 | 0.7 | 133 |
| `sagemaker-family-space` | 0.2 | 0.7 | 131 |
| `sagemaker-family-edge` | 0.2 | 0.6 | 138 |
| `sagemaker-family-labeling` | 0.2 | 0.6 | 116 |
| `sagemaker-family-notebook` | 0.2 | 0.6 | 121 |
| `sagemaker-family-device` | 0.2 | 0.6 | 123 |
| `sagemaker-family-algorithm` | 0.2 | 0.6 | 96 |
| `sagemaker-family-app` | 0.2 | 0.6 | 110 |
| `sagemaker-family-optimization` | 0.2 | 0.6 | 106 |
| `sagemaker-family-project` | 0.2 | 0.6 | 109 |
| `sagemaker-family-domain` | 0.2 | 0.6 | 92 |
| `sagemaker-family-mlflow` | 0.2 | 0.5 | 111 |
| `sagemaker-family-image` | 0.2 | 0.4 | 96 |
| `sagemaker-family-partner` | 0.1 | 0.4 | 79 |
| `sagemaker-family-compute` | 0.1 | 0.4 | 70 |
| `sagemaker-family-compilation` | 0.1 | 0.4 | 76 |
| `sagemaker-family-workteam` | 0.1 | 0.4 | 76 |
| `sagemaker-family-workforce` | 0.1 | 0.4 | 73 |
| `sagemaker-family-hyper` | 0.1 | 0.3 | 49 |
| `sagemaker-family-flow` | 0.1 | 0.3 | 59 |
| `sagemaker-family-transform` | 0.1 | 0.3 | 50 |
| `sagemaker-family-lineage` | 0.1 | 0.3 | 60 |
| `sagemaker-family-artifact` | 0.1 | 0.3 | 55 |
| `sagemaker-family-data` | 0.1 | 0.3 | 43 |
| `sagemaker-family-processing` | 0.1 | 0.3 | 43 |
| `sagemaker-family-action` | 0.1 | 0.3 | 49 |
| `sagemaker-family-code` | 0.1 | 0.2 | 53 |
| `sagemaker-family-context` | 0.1 | 0.2 | 48 |
| `sagemaker-family-scaling` | 0.1 | 0.2 | 43 |
| `sagemaker-family-experiment` | 0.1 | 0.2 | 48 |
| `sagemaker-family-user` | 0.1 | 0.2 | 45 |
| `sagemaker-family-human` | 0.1 | 0.2 | 41 |
| `sagemaker-family-studio` | 0.1 | 0.2 | 38 |
| `sagemaker-family-add` | 0.1 | 0.2 | 24 |
| `sagemaker-family-association` | 0.1 | 0.2 | 30 |
| `sagemaker-family-presigned` | 0.0 | 0.1 | 28 |
| `sagemaker-family-replace` | 0.0 | 0.1 | 20 |
| `sagemaker-family-reboot` | 0.0 | 0.1 | 20 |
| `sagemaker-family-tag` | 0.0 | 0.1 | 25 |
| `sagemaker-family-subscribed` | 0.0 | 0.1 | 22 |
| `sagemaker-family-describe` | 0.0 | 0.1 | 18 |
| `sagemaker-family-delete` | 0.0 | 0.1 | 18 |
| `sagemaker-family-ultra` | 0.0 | 0.1 | 16 |
| `sagemaker-family-stage` | 0.0 | 0.1 | 16 |
| `sagemaker-family-resource` | 0.0 | 0.1 | 17 |
| `sagemaker-family-ui` | 0.0 | 0.1 | 16 |
| `sagemaker-family-sagemaker` | 0.0 | 0.1 | 22 |
| `sagemaker-family-reserved` | 0.0 | 0.1 | 11 |
| `sagemaker-family-candidates` | 0.0 | 0.1 | 9 |
| `sagemaker-family-aliase` | 0.0 | 0.1 | 10 |
| `sagemaker-family-extend` | 0.0 | 0.0 | 7 |
| `sagemaker-family-session` | 0.0 | 0.0 | 7 |
| all 67 jars | 15.8 | 49.5 | 8073 |

All 8073 classes of the published jar are in exactly one split jar (the extracted total is a little larger: each jar
carries its own manifest, license and notice).

## Verification

`verify/` depends on `sagemaker-requests`, `sagemaker-core` and the `model`, `training` and `transform` families only:
17.7 MB extracted (2425 classes) against 47.8 MB for the published jar. Its test builds a synchronous
client against `http://localhost:1` and calls eight operations; each must fail on the connection, which proves the client
linked, the verifier accepted it with 61 families absent, and the request was marshalled:

- CreateModel: SdkClientException (connection) - linked and marshalled
- DescribeModel: SdkClientException (connection) - linked and marshalled
- ListModels: SdkClientException (connection) - linked and marshalled
- CreateTrainingJob: SdkClientException (connection) - linked and marshalled
- DescribeTrainingJob: SdkClientException (connection) - linked and marshalled
- ListTrainingJobs: SdkClientException (connection) - linked and marshalled
- CreateTransformJob: SdkClientException (connection) - linked and marshalled
- DescribeTransformJob: SdkClientException (connection) - linked and marshalled
- CreateCluster (family not on the classpath): java.lang.NoClassDefFoundError: software/amazon/awssdk/services/sagemaker/model/SearchResponse

The last line is a reflective call (`SageMakerClient.class.getMethod(...)`): reflection over the client interface resolves
every method's signature, so it needs every operation's **response** class too. Libraries that reflect over the client
(mocking frameworks, some proxies) would need the responses in `sagemaker-requests` as well: 399 top-level response
classes, 5.2 MB extracted. A direct call to an operation whose family is missing fails with `NoClassDefFoundError` on its
first missing class.

## Reproduce

Everything here comes from the tools in `tools/`, JDK 17+ and Python 3 only:

```bash
# 1. The analysis: operations, families, the core, the async jar, one user's need; the class list of each jar.
java tools/JarSplit.java sagemaker-2.44.10.jar --uses CreateModel,DescribeModel,ListModels,CreateTrainingJob,DescribeTrainingJob,ListTrainingJobs,CreateTransformJob,DescribeTransformJob --lists lists
# 2. The module poms from those lists (this directory's core/, requests/, async/, families/).
python tools/generate_poms.py lists
# 3. Build and verify (below), then measure the jars.
python tools/measure.py sagemaker-2.44.10.jar
```

`JarSplit.java` reads the jar's class files directly (the constant pool: the classes each class names, its superclass
and interfaces); it builds nothing and needs no library. Any AWS SDK v2 service jar works the same way.

## Slimming in your own build, until a split exists

The same analysis tells an application which classes it needs. `JarSplit.java --keep-list keep.txt --stub-list stub.txt`
writes them, and `tools/SlimJar.java <in.jar> keep.txt stub.txt <out.jar>` writes the slim jar (a Gradle artifact
transform can apply the same logic to every classpath of a build: compile, tests, packaging). Three levels, measured on
an application calling the eight operations above, its test suites (about 2 000 tests) run on each:

| Level | Keeps | Extracted | Jar | Result |
| --- | --- | ---: | ---: | --- |
| A | every class the client names (each operation's request, response, builder, marshaller, iterable; the exceptions) and the used operations' closures | 25.7 MB | 7.8 MB | all tests pass |
| B | as A, but the unused operations' 2 798 named classes replaced by empty stubs of the same name, flags and superclass | **4.9 MB** | **2.3 MB** | all tests pass; calling an unused operation no longer compiles |
| C | nothing for unused operations | 3.9 MB | — | the client doesn't link: `NoClassDefFoundError` on another operation's request |

Level C fails for the reason the split above needs `sagemaker-requests`: the verifier loads every operation's request
(and marshaller) when it links the client. An empty stub satisfies it, so a build can go to 4.9 MB today; a split in the
SDK would serve every user without build tricks.

## Rebuild

From the repository root, in a container (nothing of the build runs on the host):

```bash
docker run --rm -v "$PWD":/src -v sagemaker-poc-m2:/root/.m2 -w /src \
  eclipse-temurin:17.0.21_9-jdk-noble ./mvnw -f poc/sagemaker-split/pom.xml -B verify
```

The poms are generated from the class lists (`tools/`); changing the SDK version means regenerating the lists and the poms.

## Caveats

- **Split packages.** `software.amazon.awssdk.services.sagemaker.model` spans many jars. That is fine on the classpath
  (Lambda, most applications) but not on the module path: the SDK's jars declare an `Automatic-Module-Name`, and two
  automatic modules can't share a package. A real split would need a package per family or a classpath-only artifact.
- **The client still names every operation**, so `sagemaker-requests` (requests and marshallers) has to be complete.
  Going lower means splitting the client itself (a client per family), which changes the API.
- **This repackages a release**; it doesn't change the code generator. The real fix would be a codegen option that emits
  a service's model and transform classes into several modules (the generator already separates the model package from
  the client's, see `shareModelConfig`, which does the opposite: two services in one module).
- Proof of concept quality: the family assignment is by name heuristics, and the lists were computed for 2.44.10.
