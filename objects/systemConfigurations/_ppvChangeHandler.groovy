import com.evolveum.midpoint.xml.ns._public.common.common_3.*
import com.evolveum.midpoint.prism.path.ItemPath
import javax.xml.namespace.QName


if (focus == null ||
        focus.getOid() == null ||
        focus.getOid() == '00000000-0000-0000-0000-000000000002') {
    return null
}

if (modelContext?.getFocusContext()?.getPrimaryDelta()?.isDelete() ||
        modelContext?.getFocusContext()?.getSecondaryDelta()?.isDelete()) {
    return null
}

def ARCHETYPE_PRAC_OID = '90000001-8115-44e9-b05b-8982c33a6e2b'
if (!focus?.getArchetypeRef()?.find { it?.getOid() == ARCHETYPE_PRAC_OID }) {
    return null
}

// -----------------------------------------------------------------------------
// KONSTANTY
// -----------------------------------------------------------------------------

String NS_USER_EXT = 'http://ami.cz/xml/ns/userExtension'

String LR_ACCOUNT_IN_AD_INTERNAL_ROLE_OID = 'eea88bce-f639-4730-a340-78f84fafa4f4'
String IDM_BASIC_USER_INTERNAL_ROLE_OID   = 'e24a56ca-655b-4f12-8665-9075a0bf38da'
String ARCHETYPE_INTERNAL_OID             = '90000001-8115-44e9-b05b-8982c33a6e2b'
String LR_ACCOUNT_IN_ZIMBRA_ROLE_OID      = '20a20003-97c2-4810-8bd6-cc523adba4c1'

def ignoredAssignmentTargetOids = [
        LR_ACCOUNT_IN_AD_INTERNAL_ROLE_OID,
        IDM_BASIC_USER_INTERNAL_ROLE_OID,
        ARCHETYPE_INTERNAL_OID,
        LR_ACCOUNT_IN_ZIMBRA_ROLE_OID
] as Set

def APP_ROLE_ARCHETYPE_OIDS   = ['98000002-fc6e-41da-aaa5-ae4cc04e18a0'] as Set
def LOGIN_ROLE_ARCHETYPE_OIDS = ['98000010-4c7b-4f4d-8b57-e5a5d70d470c'] as Set
def IDM_ROLE_ARCHETYPE_OIDS   = ['98100002-9d08-40e1-aaa2-508673b1e4dd'] as Set

// -----------------------------------------------------------------------------
// CONTEXT SHORTCUTS
// -----------------------------------------------------------------------------

def focusContext = modelContext?.focusContext
def objectNew    = focusContext?.objectNew?.asObjectable()
def primary      = focusContext?.primaryDelta
def secondary    = focusContext?.secondaryDelta

// -----------------------------------------------------------------------------
// HELPERY
// -----------------------------------------------------------------------------

def normalizeRelation = { QName rel ->
    rel?.localPart ?: 'default'
}

def assignmentDeleteKey = { AssignmentType assignment ->
    assignment?.id != null
            ? "id:${assignment.id}"
            : "oid:${assignment?.targetRef?.oid}|rel:${normalizeRelation(assignment?.targetRef?.relation)}|type:${assignment?.targetRef?.type}"
}

def resolvedTargetCache = [:]

def resolveTarget = { ObjectReferenceType ref ->
    def oid = ref?.oid
    if (!oid) return null
    if (!resolvedTargetCache.containsKey(oid)) {
        resolvedTargetCache[oid] = midpoint.resolveReferenceIfExists(ref)
    }
    return resolvedTargetCache[oid]
}

def hasAnyArchetype = { ObjectType obj, Set<String> archetypeOids ->
    def targetArchetypeOids = ((obj?.archetypeRef ?: []).collect { it?.oid }.findAll { it }) as Set
    !targetArchetypeOids.intersect(archetypeOids).isEmpty()
}

def assignmentsToDeleteByKey = [:]

def registerAssignmentsForDelete = { Collection<AssignmentType> assignments, String reason ->
    (assignments ?: []).each { AssignmentType assignment ->
        def key = assignmentDeleteKey(assignment)
        if (!assignmentsToDeleteByKey.containsKey(key)) {
            assignmentsToDeleteByKey[key] = [assignment: assignment, reason: reason]
        }
    }
}

def toDeleteContainerValue = { AssignmentType assignment ->
    if (assignment?.id != null) {
        def deleteAssignment = new AssignmentType()
        deleteAssignment.id = assignment.id
        return deleteAssignment.asPrismContainerValue()
    }
    return assignment?.clone()?.asPrismContainerValue()
}

// -----------------------------------------------------------------------------
// DETEKCE ZMENY ppvMainRef
// -----------------------------------------------------------------------------

def ppvMainRefItemPath = ItemPath.create(UserType.F_EXTENSION, new QName(NS_USER_EXT, 'ppvMainRef'))

// set/predefined:all konsolidace negeneruje REPLACE kdyz se OID nezmenilo,
// takze hasItemDelta() spolehlive odchyti jen skutecnou zmenu referencovaneho PPV.
def ppvMainRefChangedInDelta =
        (primary?.hasItemDelta(ppvMainRefItemPath) ?: false) ||
        (secondary?.hasItemDelta(ppvMainRefItemPath) ?: false)

// -----------------------------------------------------------------------------
// CLEANUP PO ZMENE ppvMainRef
// -----------------------------------------------------------------------------
// Employee Assignment Template (absolutni rezim + range condition) spravuje:
//   PPV role, OrgUnit EKLIS, WorkPlace EKLIS, LR eDirectory, IdM Basic User Internal.
// Hook odstranovany role mimo rozsah sablony: App, Login (krome LR eDirectory), IdM (krome IdM Basic).

if (ppvMainRefChangedInDelta) {
    def currentAssignments = (objectNew?.assignment ?: []).findAll { AssignmentType assignment ->
        !(assignment?.targetRef?.oid in ignoredAssignmentTargetOids)
    }

    def toRemove = currentAssignments.findAll { AssignmentType assignment ->
        def target = resolveTarget(assignment?.targetRef)
        if (target == null) return false
        def oid = target?.oid

        if (hasAnyArchetype(target, APP_ROLE_ARCHETYPE_OIDS))   return true
        if (hasAnyArchetype(target, LOGIN_ROLE_ARCHETYPE_OIDS)) return oid != LR_ACCOUNT_IN_AD_INTERNAL_ROLE_OID
        if (hasAnyArchetype(target, IDM_ROLE_ARCHETYPE_OIDS))   return oid != IDM_BASIC_USER_INTERNAL_ROLE_OID

        return false
    }

    registerAssignmentsForDelete(toRemove, 'ppvMainRefChanged')
    log.info("ppvChangeHandler: ppvMainRef zmeneno, ke smazani {} assignmentu", toRemove.size())
}

// -----------------------------------------------------------------------------
// APLIKOVAT DELETE DELTY
// -----------------------------------------------------------------------------

boolean changed = false

assignmentsToDeleteByKey.values().each { Map entry ->
    AssignmentType assignment = (AssignmentType) entry.assignment
    String reason = entry.reason

    def deleteValue = toDeleteContainerValue(assignment)
    if (deleteValue == null) return

    def assignmentDelta = prismContext.deltaFor(UserType.class)
            .item(UserType.F_ASSIGNMENT)
            .delete(deleteValue)
            .asItemDelta()

    log.info(
            "ppvChangeHandler: User={} mazani assignment id={} targetOid={} targetName={} relation={} reason={}",
            focus?.name,
            assignment?.id,
            assignment?.targetRef?.oid,
            resolveTarget(assignment?.targetRef)?.name,
            normalizeRelation(assignment?.targetRef?.relation),
            reason
    )

    focusContext.swallowToSecondaryDelta(assignmentDelta)
    changed = true
}

if (changed) {
    modelContext.rot()
}

return null
