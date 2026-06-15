import com.evolveum.midpoint.xml.ns._public.common.common_3.TimeIntervalStatusType
import static com.evolveum.midpoint.schema.GetOperationOptions.createNoFetchCollection
import com.evolveum.midpoint.xml.ns._public.common.common_3.*
import com.evolveum.midpoint.prism.path.ItemPath
import com.evolveum.midpoint.prism.PrismConstants
import com.evolveum.midpoint.prism.query.ObjectQuery
import javax.xml.namespace.QName


// kdyz neni kde brat, tak hned vypadneme
if (focus == null || focus.getOid() == null || focus.getOid() == '00000000-0000-0000-0000-000000000002') {
    log.info("exit 1")
    return null
}

// kdyz se jedna o smazani, tak vypadneme
if (modelContext?.getFocusContext()?.getPrimaryDelta()?.isDelete()) {
    log.info("exit 2")
    return null
}
if (modelContext?.getFocusContext()?.getSecondaryDelta()?.isDelete()) {
    log.info("exit 3")
    return null
}
// kdyz to neni ext, tak take vypadneme
if (!focus?.getArchetypeRef()?.find {
    ["90000004-1950-42b0-a2e8-3c2eb8a3a969"]?.contains(it?.getOid())
}
) {
    log.info("exit 4")
    return null
}

// pokud je ucet platny nebo ma platnost v budoucnu, tak take vypadneme
if (    focus?.getActivation()?.getEffectiveStatus()?.equals(ActivationStatusType.ENABLED) &&
        (focus?.getActivation()?.getValidityStatus()?.equals(TimeIntervalStatusType.IN) || focus?.getActivation()?.getValidityStatus()?.equals(TimeIntervalStatusType.BEFORE))
) {
    log.info("exit 5")
    return null
}


// jedna se o expiraci
// najdeme aplikacni role, login role (vyjimkou LR AD), auth role, organizace (oj a pm) a odebereme je

def NS_ROLE_EXT = 'http://ami.cz/xml/ns/roleExtension'

changed = false
UserType user = (UserType) focus

for (def assignment in user?.assignment) {
    if (assignment?.targetRef) {
        if (assignment?.targetRef?.type == RoleType.COMPLEX_TYPE) {
            final String PPV_ROLE_ARCHETYPE_OID = "cfebaee8-a067-427c-bb0f-d25a20d2d48b"
            final String APP_ROLE_ARCHETYPE_OID = "98000002-fc6e-41da-aaa5-ae4cc04e18a0"
            final String LOGIN_ROLE_ARCHETYPE_OID = "98000010-4c7b-4f4d-8b57-e5a5d70d470c"
            final String AUTH_ROLE_ARCHETYPE_OID = "98100001-48b6-42e5-bf1f-0285ba099c7c"
            final String IDM_ROLE_ARCHETYPE_OID = "98100002-9d08-40e1-aaa2-508673b1e4dd"

            role = mzpUtils.execute("resolveReference", ["oid": assignment?.targetRef?.oid, "type": assignment?.targetRef?.type])

            if (role == null) {
                log.info("exit 6")
                continue
            }

            boolean isPpvRole = mzpUtils.execute("hasArchetype", ["object": role, "archetypeOid": PPV_ROLE_ARCHETYPE_OID])
            boolean isAppRole = mzpUtils.execute("hasArchetype", ["object": role, "archetypeOid": APP_ROLE_ARCHETYPE_OID])
            boolean isLoginRole = mzpUtils.execute("hasArchetype", ["object": role, "archetypeOid": LOGIN_ROLE_ARCHETYPE_OID])
            boolean isAuthRole = mzpUtils.execute("hasArchetype", ["object": role, "archetypeOid": AUTH_ROLE_ARCHETYPE_OID])
            boolean isIdMRole = mzpUtils.execute("hasArchetype", ["object": role, "archetypeOid": IDM_ROLE_ARCHETYPE_OID])

            // cannot remove LR: Ucet v eDirectory, only disable (from activation mapping)
            boolean isEdLr = (assignment?.targetRef?.oid == "80e638d3-c26c-4a3a-b591-cd0e043afa23")
            if (isEdLr && isLoginRole) {
                log.info("exit isEdLr")
                continue
            }

            // cannot remove IdM: Bezny Uzivatel Externista, user was disabled = cant login
            boolean isIdMBasicExternal = (assignment?.targetRef?.oid == "7efdb12d-7aa7-44a9-8ed8-a283407028ff")
            if (isIdMBasicExternal && isIdMRole) {
                log.info("exit isIdMBasicExternal")
                continue
            }

            log.info("submitting delta for assignment removal: assignment {} id={} for the disabled user (name: {}", role?.name, assignment?.id, user?.name)

            delta = midpoint.getPrismContext().deltaFactory().container().createModificationDelete(UserType.F_ASSIGNMENT, UserType.class, assignment.clone())
            modelContext?.focusContext?.swallowToPrimaryDelta(delta)
            changed = true
            log.info("Remove assignment {} id={} for the disabled user (name: {}", role?.name, assignment?.id, user?.name)
        } else if (assignment?.targetRef?.type == OrgType.COMPLEX_TYPE) {
            final String WP_ORG_ARCHETYPE_OID = "1df87d68-d72e-4594-8831-b83a69ee2639"
            final String OU_ORG_ARCHETYPE_OID = "4b6220ba-ebf5-42b7-9d77-d30159f7cdbe"

            org = mzpUtils.execute("resolveReference", ["oid": assignment?.targetRef?.oid, "type": assignment?.targetRef?.type])

            if (org == null) {
                log.info("exit 8")
                continue
            }

            boolean isWpOrg = mzpUtils.execute("hasArchetype", ["object": org, "archetypeOid": WP_ORG_ARCHETYPE_OID])
            boolean isOuOrg = mzpUtils.execute("hasArchetype", ["object": org, "archetypeOid": OU_ORG_ARCHETYPE_OID])

            if (!isOuOrg) {
                log.info("exit 9")
                continue
            }

            log.info("submitting delta for assignment removal: assignment {} id={} for the disabled user (name: {}", role?.name, assignment?.id, user?.name)

            delta = midpoint.getPrismContext().deltaFactory().container().createModificationDelete(UserType.F_ASSIGNMENT, UserType.class, assignment.clone())
            modelContext?.focusContext?.swallowToPrimaryDelta(delta)
            changed = true
            log.info("Remove assignment {} id={} for the disabled user (name: {}", org?.name, assignment?.id, user?.name)
        }
    }
}

log.info("exit 10")

if (changed)
    modelContext.rot()