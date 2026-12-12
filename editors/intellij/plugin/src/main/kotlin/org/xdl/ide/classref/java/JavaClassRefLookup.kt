package org.xdl.ide.classref.java

import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.codeInsight.completion.impl.CamelHumpMatcher
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.psi.util.PsiUtil
import com.intellij.util.Processor
import org.xdl.ide.classref.ClassCandidate
import org.xdl.ide.classref.ClassRefLookup
import org.xdl.ide.classref.ClassRef

/**
 * A [ClassRefLookup] over the class index of the IDE (`docs/specs/intellij-lsp4ij-plugin.md` §4.9). It reads the
 * Java classes of the project and its libraries, and the Kotlin and Groovy classes through the light classes that
 * their plugins index. `xdl-java.xml` registers it only where the Java plugin is installed.
 *
 * A slot with a supertype that the index finds offers the inheritors of that type. A slot without a supertype, or
 * whose supertype the project does not have, offers any class that a typed name matches. With nothing typed, it
 * offers none. The lookup matches a typed name against the simple name, and against the qualified name when it has a
 * dot.
 *
 * The lookup offers only the classes that Java source can name. That excludes anonymous and local classes, type
 * parameters, names with `$`, and nested classes where [ClassRef.nestedAllowed] is false. When more classes match
 * than the limit, it keeps the best matches: a real prefix before a camel-hump match, and the project's classes
 * before a library's.
 */
class JavaClassRefLookup : ClassRefLookup {

    override fun candidates(project: Project, ref: ClassRef, matcher: PrefixMatcher, limit: Int): List<ClassCandidate> {
        if (DumbService.isDumb(project)) return emptyList()
        val scope = GlobalSearchScope.allScope(project)
        val inProject = GlobalSearchScope.projectScope(project)
        val supertype = ref.supertype?.let { JavaPsiFacade.getInstance(project).findClass(it, scope) }
        val prefix = matcher.prefix
        val classes: List<PsiClass> = when {
            supertype != null -> ArrayList<PsiClass>().also { all ->
                ClassInheritorsSearch.search(supertype, scope, true, true, false).forEach(Processor { ProgressManager.checkCanceled(); all += it; all.size < MAX_INHERITORS })
            }
            // A qualified prefix, such as `com.example.Fo` or `com.example.`, offers the classes of the package
            // it names. When there are none, it offers the classes whose simple name its last segment matches.
            '.' in prefix -> {
                val inPackage = classesOfPackage(project, prefix.substringBeforeLast('.'), scope)
                val name = prefix.substringAfterLast('.')
                if (inPackage.isNotEmpty()) inPackage else if (name.isNotEmpty()) byName(project, name, scope, inProject, limit) else emptyList()
            }
            // Deliberate: with nothing typed and no supertype, the lookup offers no class, and not every class of
            // the project and its libraries, which is not a suggestion.
            prefix.isNotEmpty() -> byName(project, prefix, scope, inProject, limit)
            else -> emptyList()
        }
        // The ranking before the limit keeps the class the user means at a common prefix, such as `H`.
        return classes.asSequence()
            .mapNotNull { c -> candidate(c, ref, matcher)?.let { it to c } }
            .distinctBy { it.first.qualifiedName }
            .sortedWith(compareByDescending<Pair<ClassCandidate, PsiClass>> { degree(matcher, it.first) }
                .thenByDescending { it.second.containingFile?.virtualFile?.let(inProject::contains) == true }
                .thenBy { it.first.simpleName }.thenBy { it.first.qualifiedName })
            .take(limit)
            .map { it.first }
            .sortedWith(compareBy({ it.simpleName }, { it.qualifiedName }))
            .toList()
    }

    /** How well [matcher] matches the name of [c] that [matchedName] picks. */
    private fun degree(matcher: PrefixMatcher, c: ClassCandidate): Int =
        matcher.matchingDegree(matchedName(matcher, c.qualifiedName, c.simpleName))

    /**
     * The name of a class, of its [qualified] and its [simple] names, that [matcher] is tested against. While no dot
     * is typed, only the simple name is tested, so that `GrP` finds `GreetingPlugin` and not every class nested in it.
     */
    private fun matchedName(matcher: PrefixMatcher, qualified: String, simple: String): String =
        if ('.' in matcher.prefix) qualified else simple

    /**
     * The classes of package [name] and the classes nested directly in them, empty when the project has no such
     * package.
     */
    private fun classesOfPackage(project: Project, name: String, scope: GlobalSearchScope): List<PsiClass> =
        JavaPsiFacade.getInstance(project).findPackage(name)?.getClasses(scope)?.flatMap { listOf(it) + it.innerClasses } ?: emptyList()

    /**
     * The classes whose simple name [name] camel-hump matches: those of the [limit] best-matching names, the
     * project's names first. This function ranks the names before it reads their classes, so that a short prefix
     * does not fill the limit with the names that sort first.
     */
    private fun byName(project: Project, name: String, scope: GlobalSearchScope, inProject: GlobalSearchScope, limit: Int): List<PsiClass> {
        val names = PsiShortNamesCache.getInstance(project)
        val nameMatcher = CamelHumpMatcher(name, false)
        // This function collects the names first and reads their classes after, since the index cannot be read
        // again from inside its walk.
        val matching = HashSet<String>()
        names.processAllClassNames({ simple -> if (nameMatcher.prefixMatches(simple)) matching += simple; true }, scope, null)
        val own = HashSet<String>()
        names.processAllClassNames({ simple -> if (simple in matching) own += simple; true }, inProject, null)
        return matching.sortedWith(compareByDescending<String> { nameMatcher.matchingDegree(it) }.thenByDescending { it in own }.thenBy { it })
            .take(limit)
            .flatMap { simple -> ProgressManager.checkCanceled(); names.getClassesByName(simple, scope).asList() }
    }

    private fun candidate(c: PsiClass, ref: ClassRef, matcher: PrefixMatcher): ClassCandidate? {
        if (c is PsiAnonymousClass || c is PsiTypeParameter || PsiUtil.isLocalClass(c)) return null
        val qualified = c.qualifiedName ?: return null
        val simple = c.name ?: return null
        if ('$' in qualified) return null
        if (!ref.nestedAllowed && c.containingClass != null) return null
        if (!matcher.prefixMatches(matchedName(matcher, qualified, simple))) return null
        val pkg = PsiUtil.getPackageName(c).orEmpty()
        return ClassCandidate(qualified, simple, pkg, c.getIcon(0), c)
    }

    private companion object {
        /** The most inheritors of a supertype that the lookup reads, which bounds the walk over the index. */
        const val MAX_INHERITORS = 10_000
    }
}
