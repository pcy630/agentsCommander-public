/**
 * The provider a new form starts on (design §6.1).
 *
 * <p>The registry is the whole list of what this deployment supports, so "a single supported provider" is
 * a fact the page may preselect. A stored project default is preferred only when it is still one of those
 * providers: a project whose default was removed must show the list instead of resurrecting a dead id.
 * Everything else is a choice the user has to make before the form can submit.
 */

/**
 * @param providers the registered providers, in the order `GET /api/providers` returned them
 * @param projectDefault the project's stored default, or null for a project that has none
 * @returns the provider id the form starts on, or null when the user must choose
 */
export function initialProviderId(providers, projectDefault) {
    const supported = registeredIds(providers);
    if (typeof projectDefault === 'string' && supported.includes(projectDefault)) return projectDefault;
    return supported.length === 1 ? supported[0] : null;
}

function registeredIds(providers) {
    return (Array.isArray(providers) ? providers : [])
        .map(item => item?.providerId)
        .filter(id => typeof id === 'string' && id.length > 0);
}

/**
 * Why an existing conversation can no longer run, or null when its provider is still registered.
 *
 * <p>A conversation stores the provider it was created with; the registry is what this deployment can
 * actually start today. When those disagree the conversation is history with no executor: the page says
 * so and blocks a new send and any model/effort write. It must not fall back to "no provider" as if that
 * meant "the default permission", and it must not guess another provider — switching would run the work
 * somewhere the user never chose.
 *
 * <p>A conversation without a providerId is not judged here: that is the pre-provider legacy shape, and
 * the server still owns whatever it does with it.
 */
export function providerUnavailableReason(conversationProviderId, providers) {
    if (typeof conversationProviderId !== 'string' || conversationProviderId.length === 0) return null;
    if (registeredIds(providers).includes(conversationProviderId)) return null;
    return `这个会话使用的执行器「${conversationProviderId}」已不在本部署中；`
        + '不能发送新消息，也不能修改模型或思考强度。';
}
