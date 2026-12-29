import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles;
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment;
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer;
import org.jetbrains.kotlin.com.intellij.psi.PsiElement;
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement;
import org.jetbrains.kotlin.com.intellij.psi.PsiRecursiveElementWalkingVisitor;
import org.jetbrains.kotlin.com.intellij.psi.tree.IElementType;
import org.jetbrains.kotlin.com.intellij.psi.tree.TokenSet;
import org.jetbrains.kotlin.config.CompilerConfiguration;
import org.jetbrains.kotlin.psi.*;
import static org.jetbrains.kotlin.lexer.KtTokens.*;

/** Run in JDK 17 source-file mode with the standalone Detekt jar on the classpath. */
public final class KotlinMetrics {
    private static final TokenSet OPERANDS = TokenSet.create(IDENTIFIER, FIELD_IDENTIFIER, INTEGER_LITERAL,
        FLOAT_LITERAL, CHARACTER_LITERAL, REGULAR_STRING_PART, ESCAPE_SEQUENCE, NULL_KEYWORD, TRUE_KEYWORD, FALSE_KEYWORD);
    private static final TokenSet SEPARATORS = TokenSet.create(OPEN_QUOTE, CLOSING_QUOTE, RBRACE, RBRACKET, RPAR,
        SEMICOLON, COMMA);

    private static final class Tokens extends PsiRecursiveElementWalkingVisitor {
        private final Set<IElementType> operators = new HashSet<>();
        private final Set<String> operands = new HashSet<>();
        private int uses;

        @Override public void visitElement(PsiElement node) {
            if (node.getFirstChild() != null) {
                super.visitElement(node);
                return;
            }
            var kind = node.getNode().getElementType();
            if (OPERANDS.contains(kind)) {
                operands.add(node.getText());
                uses++;
            } else if (!WHITE_SPACE_OR_COMMENT_BIT_SET.contains(kind) && !SEPARATORS.contains(kind)) {
                operators.add(kind);
            }
        }

        double difficulty() {
            return operands.isEmpty() ? 0.0 : 0.5 * operators.size() * uses / operands.size();
        }
    }

    private record Result(String location, double difficulty) {}

    private final List<Result> functions = new ArrayList<>();
    private final List<String> issues = new ArrayList<>();
    private int longest;

    private static String name(PsiElement element) {
        if (element instanceof KtNamedFunction function) {
            return function.getName() == null ? "<anonymous>" : function.getName();
        }
        if (element instanceof KtPropertyAccessor accessor) {
            return accessor.getProperty().getName() + (accessor.isGetter() ? ".get" : ".set");
        }
        if (element instanceof KtConstructor<?>) return "<constructor>";
        if (element instanceof KtClassInitializer) return "<init>";
        if (element instanceof KtFunctionLiteral) return "<lambda>";
        return "";
    }

    private void measure(Path path, KtPsiFactory factory) throws IOException {
        var text = Files.readString(path).replace("\r\n", "\n");
        var lines = Math.toIntExact(text.lines().count());
        longest = Math.max(lines, longest);
        if (lines >= 500) issues.add(path + ": " + lines + " lines");
        var file = factory.createFile(path.getFileName().toString(), text);
        var doc = file.getViewProvider().getDocument();
        file.accept(new PsiRecursiveElementWalkingVisitor() {
            private String location(PsiElement element) {
                return path + ":" + (doc.getLineNumber(element.getTextOffset()) + 1);
            }

            @Override public void visitElement(PsiElement element) {
                if (element instanceof PsiErrorElement error) {
                    issues.add(location(element) + ": " + error.getErrorDescription());
                }
                if (element instanceof KtUserType type && "Any".equals(type.getReferencedName())) {
                    issues.add(location(element) + ": use a concrete type");
                }
                var symbol = name(element);
                if (!symbol.isEmpty()) {
                    var tokens = new Tokens();
                    element.accept(tokens);
                    var label = location(element) + " " + symbol;
                    functions.add(new Result(label, tokens.difficulty()));
                    if (tokens.difficulty() >= 80) issues.add(label + ": difficulty " + tokens.difficulty());
                }
                super.visitElement(element);
            }
        });
    }

    private void run(KtPsiFactory factory) throws IOException {
        int count = 0;
        for (var root : List.of("app/src", "quality/replay")) {
            try (var files = Files.walk(Path.of(root))) {
                var kotlin = files.filter(path -> path.toString().endsWith(".kt")).sorted().toList();
                for (var path : kotlin) measure(path, factory);
                count += kotlin.size();
            }
        }
        System.out.printf("%d Kotlin files, longest %d lines, %d declarations and lambdas%n",
            count, longest, functions.size());
        if (functions.isEmpty()) throw new IllegalStateException("Run from the XP-Sleep project root.");
        functions.stream().sorted(Comparator.comparingDouble(Result::difficulty).reversed()).limit(12)
            .forEach(item -> System.out.printf(Locale.ROOT, "%.2f %s%n", item.difficulty(), item.location()));
        issues.forEach(System.err::println);
        if (!issues.isEmpty()) throw new IllegalStateException(issues.size() + " finding(s)");
    }

    public static void main(String[] args) throws IOException {
        var disposable = Disposer.newDisposable();
        try {
            var env = KotlinCoreEnvironment.createForProduction(disposable, new CompilerConfiguration(),
                EnvironmentConfigFiles.JVM_CONFIG_FILES);
            new KotlinMetrics().run(new KtPsiFactory(env.getProject(), false));
        } finally { Disposer.dispose(disposable); }
    }
}
