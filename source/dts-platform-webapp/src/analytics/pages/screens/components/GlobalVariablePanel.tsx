import { isDepartmentVariableKey, useScreenRuntime } from '../ScreenRuntimeContext';
import '../ScreenRuntimeShell.css';

export function GlobalVariablePanel() {
    const { definitions, values, setVariable, runtimeMeta } = useScreenRuntime();
    const viewerScope = runtimeMeta?.viewerScope;

    if (!definitions.length) {
        return null;
    }

    return (
        <div className="runtime-control-card global-variable-panel">
            <div className="runtime-control-card__title">运行时变量</div>
            <div className="global-variable-panel__list">
                {definitions.map((item) => {
                    const key = item.key;
                    const value = values[key] ?? '';
                    const constrainToAuthorizedDepts =
                        viewerScope?.scope === 'DEPTS' && isDepartmentVariableKey(key);
                    return (
                        <label key={key} className="global-variable-panel__field">
                            <span className="global-variable-panel__label">{item.label || key}</span>
                            {constrainToAuthorizedDepts ? (
                                <select
                                    value={value}
                                    onChange={(e) => setVariable(key, e.target.value, 'global-variable-panel')}
                                    className="runtime-control-input"
                                >
                                    <option value="">全部已授权部门</option>
                                    {(viewerScope.deptCodes || []).map((code) => (
                                        <option key={code} value={code}>
                                            {viewerScope.deptLabels?.[code] || code}
                                        </option>
                                    ))}
                                </select>
                            ) : (
                                <input
                                    type={item.type === 'number' ? 'number' : item.type === 'date' ? 'date' : 'text'}
                                    value={value}
                                    onChange={(e) => setVariable(key, e.target.value, 'global-variable-panel')}
                                    className="runtime-control-input"
                                />
                            )}
                        </label>
                    );
                })}
            </div>
        </div>
    );
}
