package io.github.prjudge;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ArchitectureTest {
    @Test
    void domainHasNoAdapterImportsAndCallSitesStayReadable() throws Exception {
        assertEquals(List.of(), inspect(Path.of("src")));
    }

    @Test
    void detectsRegressionsWithoutMatchingText(@TempDir Path folder) throws Exception {
        Files.writeString(folder.resolve("Example.java"), """
                package demo.domain;
                import java.net.URI;
                class Example {
                    String label = "send(true, false)";
                    int count = ok ? ready ? 1 : 2 : 3;
                    void run() { send(false, true); send(true, count, false); }
                }
                """);
        assertEquals(List.of("Example.java: adapter dependency", "Example.java: nested conditional",
                "Example.java: adjacent flags"), inspect(folder));
    }

    private List<String> inspect(Path root) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var findings = new ArrayList<String>();
        try (var paths = Files.walk(root);
             var manager = compiler.getStandardFileManager(null, Locale.ROOT, null)) {
            var sources = paths.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            assertFalse(sources.isEmpty());
            var units = manager.getJavaFileObjectsFromPaths(sources);
            var parser = (JavacTask) compiler.getTask(null, manager, null, null, null, units);
            for (var unit : parser.parse()) {
                String name = Path.of(unit.getSourceFile().toUri()).getFileName().toString();
                new SourceReview(name, findings).scan(unit, null);
            }
        }
        return findings;
    }

    private static final class SourceReview extends TreeScanner<Void, Void> {
        private final String file;
        private final List<String> findings;
        private int conditionalDepth;

        SourceReview(String file, List<String> findings) {
            this.file = file;
            this.findings = findings;
        }

        @Override
        public Void visitCompilationUnit(CompilationUnitTree unit, Void unused) {
            if (unit.getPackageName().toString().endsWith(".domain")) {
                for (var dependency : unit.getImports()) {
                    String name = dependency.getQualifiedIdentifier().toString();
                    if (!name.startsWith("java.util.") && !name.startsWith("java.math.") &&
                            !name.startsWith("io.github.prjudge.domain.")) {
                        findings.add(file + ": adapter dependency");
                    }
                }
            }
            return super.visitCompilationUnit(unit, unused);
        }

        @Override
        public Void visitConditionalExpression(ConditionalExpressionTree expression, Void unused) {
            if (conditionalDepth > 0) findings.add(file + ": nested conditional");
            conditionalDepth++;
            super.visitConditionalExpression(expression, unused);
            conditionalDepth--;
            return null;
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree method, Void unused) {
            inspectArguments(method.getArguments());
            return super.visitMethodInvocation(method, unused);
        }

        @Override
        public Void visitNewClass(NewClassTree constructor, Void unused) {
            inspectArguments(constructor.getArguments());
            return super.visitNewClass(constructor, unused);
        }

        private void inspectArguments(List<? extends ExpressionTree> arguments) {
            boolean previousFlag = false;
            for (var argument : arguments) {
                boolean flag = argument.getKind() == Tree.Kind.BOOLEAN_LITERAL;
                if (flag && previousFlag) findings.add(file + ": adjacent flags");
                previousFlag = flag;
            }
        }
    }
}
