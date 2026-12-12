# Shared by the test scripts: Lucene 10.5.2 (the version of Zayit and Pardes) from Maven Central, and the compiled classes.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD="$ROOT/build"
LIB="$BUILD/lib"
mkdir -p "$LIB" "$BUILD/classes"
for a in lucene-core lucene-analysis-common lucene-queryparser; do
  [ -f "$LIB/$a-10.5.2.jar" ] || curl -sSf -o "$LIB/$a-10.5.2.jar" "https://repo1.maven.org/maven2/org/apache/lucene/$a/10.5.2/$a-10.5.2.jar"
done
CP="$LIB/*:$BUILD/classes"
javac -cp "$LIB/*" -d "$BUILD/classes" "$ROOT"/packer/*.java "$ROOT"/test/*.java
java_run() { java -Xmx10g -cp "$CP" "$@" 2>&1 | grep -v "JAVA_\|^Picked\|WARNING\|^$\|Vectorization"; }
